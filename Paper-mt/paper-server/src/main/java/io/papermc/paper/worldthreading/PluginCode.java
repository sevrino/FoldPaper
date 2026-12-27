package io.papermc.paper.worldthreading;

import com.mojang.logging.LogUtils;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import java.io.File;
import java.io.IOException;
import java.net.URL;
import java.security.CodeSource;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.stream.Collectors;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.slf4j.Logger;

/**
 * Decides how plugin code has to be isolated.
 *
 * <p>The Bukkit API asks for access to other worlds by itself. Code which uses server internals does not,
 * so it only runs while every other world and region is stopped. A plugin counts as such unless
 * everything its jar refers to is known to be harmless: the plugin itself, the API, libraries of the
 * server and the JDK without reflection. In particular a plugin using classes of other plugins does not
 * pass, as those could use internals on its behalf.
 *
 * <p>Nothing here keeps plugins or their class loaders from being collected.
 */
public final class PluginCode {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ClassLoader SERVER = PluginCode.class.getClassLoader();
    /** Names of plugins which are only isolated from other plugin code even though they do not pass the check. */
    private static final Set<String> TRUSTED = Arrays.stream(System.getProperty("paper.world-threading.trusted-plugins", "").split(","))
        .map(String::trim).filter(name -> !name.isEmpty()).collect(Collectors.toUnmodifiableSet());

    private static final Set<String> REFLECTION = Set.of(
        "java/lang/reflect/Method", "java/lang/reflect/Field", "java/lang/reflect/Constructor", "java/lang/reflect/AccessibleObject",
        "java/lang/reflect/Executable", "java/lang/reflect/Proxy", "java/lang/invoke/MethodHandle", "java/lang/invoke/VarHandle",
        "java/net/URLClassLoader", "java/util/ServiceLoader",
        "java/beans/Expression", "java/beans/Statement", "java/beans/EventHandler", "java/beans/XMLDecoder",
        "com/google/common/reflect/Invokable", "com/google/common/reflect/Reflection",
        "org/codehaus/plexus/util/ReflectionUtils", "org/apache/logging/log4j/core/util/ReflectionUtil"
    );
    /** Packages of libraries of the server which do reflection for their callers. */
    private static final List<String> REFLECTION_PACKAGES = List.of(
        "org/apache/commons/lang3/reflect/", "org/apache/commons/lang/reflect/", "io/netty/util/internal/",
        "org/codehaus/plexus/util/reflection/", "org/codehaus/plexus/util/introspection/", "org/codehaus/plexus/interpolation/reflection/"
    );

    /** Why a plugin is isolated, or an empty string. Values must not refer to the loader. */
    private static final Map<ClassLoader, String> VERDICTS = Collections.synchronizedMap(new WeakHashMap<>());
    private static final ClassValue<Boolean> FOREIGN = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            final ClassLoader loader = type.getClassLoader();
            return loader != null && loader != SERVER && loader != ClassLoader.getPlatformClassLoader() && loader != ClassLoader.getSystemClassLoader();
        }
    };

    /** The same per class, as looking it up by loader takes a lock and this is asked for each event. */
    private static final ClassValue<Boolean> UNCHECKED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            return !reason(type).isEmpty();
        }
    };

    private PluginCode() {}

    /** Whether {@code object} is implemented by a plugin, such as an entity or goal extending a class of the server. */
    public static boolean isForeign(final @Nullable Object object) {
        return object != null && FOREIGN.get(object.getClass());
    }

    public static boolean needsIsolation(final Plugin plugin) {
        return isForeign(plugin) && UNCHECKED.get(plugin.getClass()) && (TRUSTED.isEmpty() || !TRUSTED.contains(plugin.getName()));
    }

    /**
     * Same, but for one listener. A plugin which runs scripts registers the listeners of all of them, and
     * usually needs isolation itself. A script with a class loader of its own is checked like a plugin.
     */
    public static boolean needsIsolation(final RegisteredListener registration) {
        // this is asked for every event, and the classes of a plugin itself are the usual case
        return needsIsolation(registration.getPlugin())
            && !(HARMLESS_SCRIPT.get(registration.getExecutor().getClass()) && HARMLESS_SCRIPT.get(registration.getListener().getClass()));
    }

    private static final ClassValue<Boolean> HARMLESS_SCRIPT = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            if (!FOREIGN.get(type) || type.getClassLoader() instanceof ConfiguredPluginClassLoader) {
                return false; // part of the plugin
            }
            final String reason = checkScript(type);
            if (WorldTickCoordinator.DEBUG) {
                LOGGER.info("Script class {}: {}", type.getName(), reason.isEmpty() ? "only uses the API" : reason);
            }
            return reason.isEmpty();
        }
    };

    /** What compiled scripts of Kite use to register themselves. None of it hands out anything internal. */
    private static final Set<String> KITE_API = Set.of(
        "dev/echonine/kite/Kite", "dev/echonine/kite/Kite$Companion", "dev/echonine/kite/scripting/Script",
        "dev/echonine/kite/scripting/ScriptContext", "dev/echonine/kite/scripting/CommandBuilder"
    );

    /**
     * Checks {@code type} and everything of its class loader which can be reached from it.
     *
     * @return the first reference which is not known to be harmless, or an empty string
     */
    static String checkScript(final Class<?> type) {
        final ClassLoader loader = type.getClassLoader();
        final Set<String> seen = new java.util.HashSet<>();
        final java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        final String start = type.getNestHost().getName().replace('.', '/');
        final String self = type.getName().replace('.', '/');
        for (final String name : List.of(start, self)) {
            if (seen.add(name)) {
                queue.add(name);
            }
        }
        String name;
        while ((name = queue.poll()) != null) {
            final List<String> references;
            try (final java.io.InputStream in = loader.getResourceAsStream(name + ".class")) {
                if (in == null) {
                    return name.replace('/', '.') + " could not be read";
                }
                final byte[] bytes = in.readAllBytes();
                references = new java.util.ArrayList<>(references(bytes));
                if (references.contains(SCRIPT_RUNNER) && onlyMainUsesRunner(bytes)) {
                    references.remove(SCRIPT_RUNNER);
                }
            } catch (final IOException | RuntimeException ex) {
                return name.replace('/', '.') + " could not be read: " + ex;
            }
            for (final String reference : references) {
                if (seen.contains(reference) || isHarmless(reference) || isKotlin(reference)) {
                    continue;
                }
                final Class<?> used;
                try {
                    used = reference.contains("#") ? null : Class.forName(reference.replace('/', '.'), false, loader);
                } catch (final ClassNotFoundException | LinkageError ex) {
                    return name.replace('/', '.') + " uses " + reference.replace('/', '.');
                }
                if (used != null && used.getClassLoader() == loader) {
                    seen.add(reference);
                    queue.add(reference);
                } else if (used == null || !isKiteApi(reference, used)) {
                    return name.replace('/', '.') + " uses " + reference.replace('/', '.');
                }
            }
        }
        return "";
    }

    private static final String SCRIPT_RUNNER = "kotlin/script/experimental/jvm/RunnerKt";

    /** The compiler adds a main method to each script to start it from the command line, which nothing calls here. */
    private static boolean onlyMainUsesRunner(final byte[] bytes) {
        final boolean[] ret = {true};
        new ClassReader(bytes).accept(new org.objectweb.asm.ClassVisitor(org.objectweb.asm.Opcodes.ASM9) {
            @Override
            public org.objectweb.asm.@Nullable MethodVisitor visitMethod(final int access, final String method, final String descriptor, final String signature, final String[] exceptions) {
                if (method.equals("main") && descriptor.equals("([Ljava/lang/String;)V")) {
                    return null;
                }
                return new org.objectweb.asm.MethodVisitor(org.objectweb.asm.Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(final int opcode, final String owner, final String name, final String descriptor, final boolean isInterface) {
                        ret[0] &= !owner.equals(SCRIPT_RUNNER);
                    }

                    @Override
                    public void visitInvokeDynamicInsn(final String name, final String descriptor, final org.objectweb.asm.Handle bootstrap, final Object... arguments) {
                        for (final Object argument : arguments) {
                            ret[0] &= !(argument instanceof final org.objectweb.asm.Handle handle && handle.getOwner().equals(SCRIPT_RUNNER));
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return ret[0];
    }

    /** The standard library without reflection. */
    private static boolean isKotlin(final String name) {
        return name.startsWith("kotlin/") && !name.startsWith("kotlin/reflect/") && !name.startsWith("kotlin/script/");
    }

    private static boolean isKiteApi(final String name, final Class<?> type) {
        return (KITE_API.contains(name) || name.startsWith("dev/echonine/kite/api/"))
            && type.getClassLoader() instanceof final ConfiguredPluginClassLoader loader
            && loader.getPlugin() != null && loader.getPlugin().getName().equals("Kite");
    }

    /** For code of which the plugin is not known. */
    public static boolean needsIsolation(final Object code) {
        return isForeign(code) && UNCHECKED.get(code.getClass());
    }

    /** Checks the plugin ahead of its first event, as that takes a moment. */
    public static void onEnable(final Plugin plugin) {
        if (!WorldTickCoordinator.ENABLED || !isForeign(plugin)) {
            return;
        }
        final String reason = reason(plugin.getClass());
        if (!reason.isEmpty()) {
            LOGGER.info("{} may use server internals ({}), other worlds {} while its code runs", plugin.getName(), reason,
                TRUSTED.contains(plugin.getName()) ? "keep running, as it is trusted," : "are stopped");
        }
    }

    private static String reason(final Class<?> type) {
        final ClassLoader loader = type.getClassLoader();
        String ret = VERDICTS.get(loader);
        if (ret == null) {
            ret = check(type);
            VERDICTS.put(loader, ret);
        }
        return ret;
    }

    private static String check(final Class<?> type) {
        try {
            final CodeSource source = type.getProtectionDomain().getCodeSource();
            if (source == null || source.getLocation() == null) {
                return "unknown origin";
            }
            return check(readClasses(new File(source.getLocation().toURI())));
        } catch (final Exception ex) {
            return "could not be checked: " + ex;
        }
    }

    /** Classes which exist once more for newer versions of Java are all returned, as each of them could be the one which is used. */
    static Map<String, byte[]> readClasses(final File file) throws IOException {
        final Map<String, byte[]> classes = new HashMap<>();
        try (final java.util.jar.JarFile jar = new java.util.jar.JarFile(file)) {
            for (final java.util.jar.JarEntry entry : Collections.list(jar.entries())) {
                if (entry.getName().endsWith(".class")) {
                    try (final java.io.InputStream in = jar.getInputStream(entry)) {
                        final String name = entry.getName().replaceFirst("^META-INF/versions/\\d+/", "").replaceFirst("\\.class$", "");
                        final byte[] bytes = in.readAllBytes();
                        if (classes.putIfAbsent(name, bytes) != null) {
                            classes.put(name + " (" + entry.getName() + ")", bytes);
                        }
                    }
                }
            }
        }
        return classes;
    }

    /** @return the first reference which is not known to be harmless, or an empty string */
    static String check(final Map<String, byte[]> classes) {
        final Map<String, Boolean> known = new HashMap<>();
        for (final Map.Entry<String, byte[]> entry : classes.entrySet()) {
            for (final String reference : references(entry.getValue())) {
                if (!classes.containsKey(reference) && !known.computeIfAbsent(reference, PluginCode::isHarmless)) {
                    return entry.getKey().replace('/', '.') + " uses " + reference.replace('/', '.');
                }
            }
        }
        return "";
    }

    private static List<String> references(final byte[] bytes) {
        final ClassReader reader = new ClassReader(bytes);
        final char[] buffer = new char[reader.getMaxStringLength()];
        final Set<String> ret = new java.util.TreeSet<>();
        for (int i = 1; i < reader.getItemCount(); ++i) {
            final int item = reader.getItem(i);
            if (item == 0) {
                continue; // second slot of a long or double
            }
            final int tag = reader.readByte(item - 1);
            if (tag == 7) { // class
                String name = reader.readUTF8(item, buffer);
                if (name.startsWith("[")) {
                    final int start = name.lastIndexOf('[') + 1;
                    if (name.charAt(start) != 'L') {
                        continue;
                    }
                    name = name.substring(start + 1, name.length() - 1);
                }
                ret.add(name);
            } else if (tag == 10) { // method
                final String owner = reader.readClass(item, buffer);
                final String name = reader.readUTF8(reader.getItem(reader.readUnsignedShort(item + 2)), buffer);
                if (owner.equals("java/lang/Class") && name.equals("newInstance") || name.equals("defineClass")) {
                    ret.add(owner + "#" + name);
                }
            }
        }
        return List.copyOf(ret);
    }

    private static boolean isHarmless(final String name) {
        if (REFLECTION.contains(name) || name.contains("#") || name.startsWith("javax/script/") || REFLECTION_PACKAGES.stream().anyMatch(name::startsWith)) {
            return false;
        }
        if (name.startsWith("java/") || name.startsWith("javax/")) {
            return true;
        }
        final URL resource = SERVER.getResource(name + ".class");
        if (resource == null || resource.getProtocol().equals("jrt")) { // another plugin, something missing, or internals of the JDK
            return false;
        }
        final URL server = SERVER.getResource(PluginCode.class.getName().replace('.', '/') + ".class");
        final String self = PluginCode.class.getName().replace('.', '/') + ".class";
        final String root = server.toString().substring(0, server.toString().length() - self.length());
        return !resource.toString().equals(root + name + ".class");
    }
}
