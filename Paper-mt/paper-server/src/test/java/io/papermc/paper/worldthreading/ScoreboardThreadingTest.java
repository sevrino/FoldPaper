package io.papermc.paper.worldthreading;

import net.minecraft.network.chat.Component;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import org.bukkit.support.environment.AllFeatures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.*;

/** Feature: the scoreboard API stays synchronous and may be used while worlds tick in parallel. */
@AllFeatures
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ScoreboardThreadingTest {

    private static final int THREADS = 4;
    private static final int HOLDERS = 2000;

    private final Scoreboard scoreboard = new Scoreboard();

    @Test
    void scoresAreNotLostWhileOthersIterate() {
        final Objective objective = this.scoreboard.addObjective("test", ObjectiveCriteria.DUMMY, Component.literal("test"), ObjectiveCriteria.RenderType.INTEGER, false, null);
        Threads.run(THREADS, thread -> {
            for (int i = 0; i < HOLDERS; ++i) {
                final ScoreHolder holder = ScoreHolder.forNameOnly(thread + "_" + i);
                this.scoreboard.getOrCreatePlayerScore(holder, objective).set(i);
                assertEquals(i, this.scoreboard.getPlayerScoreInfo(holder, objective).value()); // visible at once
                if (i % 200 == 0) {
                    this.scoreboard.listPlayerScores(objective);
                }
                if (i % 2 == 0) {
                    this.scoreboard.resetSinglePlayerScore(holder, objective);
                }
            }
        });
        assertEquals(THREADS * HOLDERS / 2, this.scoreboard.listPlayerScores(objective).size());
    }

    @Test
    void teamMembershipStaysConsistent() {
        final PlayerTeam even = this.scoreboard.addPlayerTeam("even");
        final PlayerTeam odd = this.scoreboard.addPlayerTeam("odd");
        Threads.run(THREADS, thread -> {
            for (int i = 0; i < HOLDERS; ++i) {
                final String name = thread + "_" + i;
                this.scoreboard.addPlayerToTeam(name, odd);
                this.scoreboard.addPlayerToTeam(name, i % 2 == 0 ? even : odd); // moves between teams
                assertSame(i % 2 == 0 ? even : odd, this.scoreboard.getPlayersTeam(name));
            }
        });
        assertEquals(THREADS * HOLDERS / 2, even.getPlayers().size());
        assertEquals(THREADS * HOLDERS / 2, odd.getPlayers().size());
    }
}
