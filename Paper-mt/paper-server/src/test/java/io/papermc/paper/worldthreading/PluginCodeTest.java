package io.papermc.paper.worldthreading;

import java.util.HashMap;
import java.util.Map;
import org.bukkit.support.environment.Normal;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import static org.junit.jupiter.api.Assertions.*;

/** Feature: only plugins which provably use nothing but the API run without stopping other worlds. */
@Normal
class PluginCodeTest {

    /** @return a class with one method which calls {@code owner.method()} */
    private static byte[] calling(final String name, final String superName, final String owner, final String method) {
        return calling(name, superName, owner, method, "run", "()V");
    }

    private static byte[] calling(final String name, final String superName, final String owner, final String method, final String caller, final String descriptor) {
        final ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, superName, null);
        final MethodVisitor code = writer.visitMethod(Opcodes.ACC_STATIC, caller, descriptor, null, null);
        code.visitCode();
        code.visitLdcInsn(5L); // takes two slots of the constant pool
        code.visitInsn(Opcodes.POP2);
        code.visitMethodInsn(Opcodes.INVOKESTATIC, owner, method, "()V", false);
        code.visitInsn(Opcodes.RETURN);
        code.visitMaxs(2, 1);
        code.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static String check(final String owner, final String method) {
        final Map<String, byte[]> classes = new HashMap<>();
        classes.put("test/Main", calling("test/Main", "java/lang/Object", owner, method));
        classes.put("test/Other", calling("test/Other", "test/Main", "java/util/List", "of"));
        return PluginCode.check(classes);
    }

    @Test
    void apiAndLibrariesAreHarmless() {
        for (final String owner : new String[]{"org/bukkit/Bukkit", "org/bukkit/entity/Villager", "io/papermc/paper/event/entity/EntityMoveEvent",
            "com/destroystokyo/paper/event/server/ServerTickEndEvent", "net/kyori/adventure/text/Component", "com/google/gson/Gson",
            "java/util/HashMap", "test/Other", "[Lorg/bukkit/World;"}) {
            assertEquals("", check(owner, "run"), owner);
        }
    }

    @Test
    void internalsAndEverythingUnknownAreIsolated() {
        for (final String owner : new String[]{"net/minecraft/server/level/ServerLevel", "org/bukkit/craftbukkit/CraftWorld",
            "io/papermc/paper/worldthreading/WorldTickCoordinator", "ca/spottedleaf/moonrise/common/util/TickThread", "java/lang/reflect/Method",
            "java/lang/invoke/VarHandle", "sun/misc/Unsafe", "com/comphenix/protocol/ProtocolLibrary"}) {
            assertEquals("test.Main uses " + owner.replace('/', '.'), check(owner, "run"));
        }
        assertNotEquals("", check("java/lang/Class", "newInstance"));
        assertNotEquals("", check("java/lang/invoke/MethodHandles$Lookup", "defineClass"));
        assertEquals("", check("java/lang/Class", "getName"));
    }

    @Test
    void reflectionThroughLibrariesIsIsolated() {
        for (final String owner : new String[]{"org/apache/commons/lang3/reflect/FieldUtils", "org/apache/commons/lang3/reflect/MethodUtils",
            "com/google/common/reflect/Invokable", "java/beans/Statement", "java/beans/Expression"}) {
            assertEquals("test.Main uses " + owner.replace('/', '.'), check(owner, "run"));
        }
        for (final String owner : new String[]{"org/apache/commons/lang3/StringUtils", "com/google/common/reflect/TypeToken", "java/beans/PropertyChangeSupport"}) {
            assertEquals("", check(owner, "run"), owner);
        }
    }

    @Test
    void allVersionsOfAClassAreChecked(@org.junit.jupiter.api.io.TempDir final java.nio.file.Path directory) throws Exception {
        final byte[] harmless = calling("test/Main", "java/lang/Object", "java/util/List", "of");
        final byte[] internal = calling("test/Main", "java/lang/Object", "net/minecraft/server/level/ServerLevel", "run");
        for (int bad = 0; bad < 3; ++bad) {
            final java.nio.file.Path file = directory.resolve(bad + ".jar");
            try (final java.util.jar.JarOutputStream jar = new java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(file))) {
                final String[] names = {"test/Main.class", "META-INF/versions/17/test/Main.class", "META-INF/versions/21/test/Main.class"};
                for (int i = 0; i < names.length; ++i) {
                    jar.putNextEntry(new java.util.jar.JarEntry(names[i]));
                    jar.write(i == bad ? internal : harmless);
                    jar.closeEntry();
                }
            }
            final Map<String, byte[]> classes = PluginCode.readClasses(file.toFile());
            assertEquals(3, classes.size());
            assertTrue(classes.containsKey("test/Main"));
            assertTrue(PluginCode.check(classes).endsWith("uses net.minecraft.server.level.ServerLevel"), "version " + bad);
        }
    }

    @Test
    void lambdasAreNotReflection() throws Exception {
        final String name = PluginCodeTest.class.getName().replace('.', '/') + "$Lambda";
        try (final java.io.InputStream in = PluginCodeTest.class.getClassLoader().getResourceAsStream(name + ".class")) {
            assertEquals("", PluginCode.check(Map.of(name, in.readAllBytes())));
        }
    }

    static final class Lambda {
        final Runnable run = () -> System.out.println(this);
        String text = "a" + this.run;
    }

    @Test
    void serverObjectsAreNotForeign() {
        assertFalse(PluginCode.isForeign(null));
        assertFalse(PluginCode.isForeign("text"));
        assertFalse(PluginCode.isForeign(new WorldTickContext()));
        final Runnable lambda = () -> {};
        assertFalse(PluginCode.isForeign(lambda));
    }

    @Test
    void classesOfOtherLoadersAreForeign() throws Exception {
        final class Loader extends ClassLoader {
            Class<?> define(final byte[] bytes) {
                return this.defineClass(null, bytes, 0, bytes.length);
            }
        }
        final ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "test/Foreign", null, "java/lang/Object", null);
        final MethodVisitor code = writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "()V", null, null);
        code.visitCode();
        code.visitVarInsn(Opcodes.ALOAD, 0);
        code.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        code.visitInsn(Opcodes.RETURN);
        code.visitMaxs(1, 1);
        code.visitEnd();
        final Object foreign = new Loader().define(writer.toByteArray()).getConstructor().newInstance();
        assertTrue(PluginCode.isForeign(foreign));
        assertTrue(PluginCode.needsIsolation(foreign)); // its origin is unknown
    }

    /** Like the class loader of a script. */
    private static final class ScriptLoader extends ClassLoader {
        private final Map<String, byte[]> classes;
        private final boolean readable;

        ScriptLoader(final Map<String, byte[]> classes, final boolean readable) {
            super(PluginCodeTest.class.getClassLoader());
            this.classes = classes;
            this.readable = readable;
        }

        @Override
        protected Class<?> findClass(final String name) throws ClassNotFoundException {
            final byte[] bytes = this.classes.get(name.replace('.', '/'));
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            return this.defineClass(name, bytes, 0, bytes.length);
        }

        @Override
        public java.io.InputStream getResourceAsStream(final String name) {
            final byte[] bytes = this.classes.get(name.replaceFirst("\\.class$", ""));
            return bytes == null ? super.getResourceAsStream(name) : this.readable ? new java.io.ByteArrayInputStream(bytes) : null;
        }
    }

    /** @return the verdict for a script whose second class, which the first one uses, calls {@code owner.method()} */
    private static String checkScript(final String owner, final String method, final boolean readable) throws Exception {
        final Map<String, byte[]> classes = new HashMap<>();
        classes.put("script/Listener", calling("script/Listener", "java/lang/Object", "script/Main", "run"));
        classes.put("script/Main", calling("script/Main", "java/lang/Object", owner, method));
        return PluginCode.checkScript(new ScriptLoader(classes, readable).loadClass("script.Listener"));
    }

    @Test
    void scriptsAreCheckedWithEverythingTheyUse() throws Exception {
        for (final String owner : new String[]{"org/bukkit/Bukkit", "java/util/HashMap", "kotlin/jvm/internal/Intrinsics", "script/Listener"}) {
            assertEquals("", checkScript(owner, "run", true), owner);
        }
        for (final String owner : new String[]{"net/minecraft/server/level/ServerLevel", "org/bukkit/craftbukkit/CraftWorld", "java/lang/reflect/Method",
            "java/lang/invoke/VarHandle", "kotlin/reflect/KClass", "kotlin/script/experimental/api/EvaluationResult", "com/comphenix/protocol/ProtocolLibrary",
            "dev/echonine/kite/Kite", "dev/echonine/kite/scripting/ScriptManager"}) { // Kite is not there, so these are something else
            assertEquals("script.Main uses " + owner.replace('/', '.'), checkScript(owner, "run", true));
        }
        assertNotEquals("", checkScript("java/lang/Class", "newInstance", true));
        assertNotEquals("", checkScript("java/util/HashMap", "run", false)); // nothing is known about it
    }

    @Test
    void onlyTheGeneratedMainMayUseTheScriptRunner() throws Exception {
        final String runner = "kotlin/script/experimental/jvm/RunnerKt";
        final byte[] generated = calling("script/Main", "java/lang/Object", runner, "runCompiledScript", "main", "([Ljava/lang/String;)V");
        assertEquals("", PluginCode.checkScript(new ScriptLoader(Map.of("script/Main", generated), true).loadClass("script.Main")));
        assertEquals("script.Main uses " + runner.replace('/', '.'), checkScript(runner, "runCompiledScript", true));
    }
}
