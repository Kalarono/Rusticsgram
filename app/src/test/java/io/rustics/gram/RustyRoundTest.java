package io.rustics.gram;

import org.junit.Test;
import static org.junit.Assert.*;

public class RustyRoundTest {
    @Test public void initialStateAndMovementAreBounded() {
        RustyRound round = new RustyRound(1);
        assertEquals(500f, round.getPlayerX(), 0f);
        assertEquals(1000, round.getMeter());
        round.setTargetX(-100);
        round.advance(250);
        assertTrue(round.getPlayerX() >= RustyRound.PLAYER_HALF_WIDTH);
        assertTrue(round.getPlayerX() < 500);
        round.setTargetX(2000);
        for (int i = 0; i < 5; i++) round.advance(250);
        assertEquals(935f, round.getPlayerX(), 0f);
    }

    @Test public void frameRatesProduceIdenticalSimulation() {
        RustyRound slow = new RustyRound(42), fast = new RustyRound(42);
        slow.setTargetX(270); fast.setTargetX(270);
        for (int i = 0; i < 100; i++) slow.advance(50);
        for (int i = 0; i < 100; i++) {
            fast.advance(16); fast.advance(17); fast.advance(17);
        }
        assertEquals(slow.getPlayerX(), fast.getPlayerX(), 0f);
        assertEquals(slow.getMeter(), fast.getMeter());
        assertEquals(slow.getScore(), fast.getScore());
        assertEquals(slow.getTokenCount(), fast.getTokenCount());
        assertTrue(slow.getTokenCount() > 0);
        for (int i = 0; i < slow.getTokenCount(); i++) {
            assertEquals(slow.getTokenX(i), fast.getTokenX(i), 0f);
            assertEquals(slow.getTokenY(i), fast.getTokenY(i), 0f);
            assertEquals(slow.isReset(i), fast.isReset(i));
        }
    }

    @Test public void pauseFreezesAndEndIsTerminal() {
        RustyRound round = new RustyRound(7);
        round.advance(100);
        int meter = round.getMeter();
        round.setPaused(true);
        round.advance(200);
        assertEquals(meter, round.getMeter());
        assertTrue(round.isPaused());
        round.setPaused(false);
        for (int i = 0; i < 100 && !round.isEnded(); i++) round.advance(250);
        assertTrue(round.isEnded());
        assertEquals(0, round.getMeter());
        int score = round.getScore();
        round.advance(250);
        assertEquals(score, round.getScore());
    }

    @Test public void catchesAndResetRestoreMeterAndAwardPoints() {
        RustyRound round = new RustyRound(42);
        boolean caughtReset = false;
        for (int tick = 0; tick < 2000 && !round.isEnded(); tick++) {
            int chosen = -1;
            for (int i = 0; i < round.getTokenCount(); i++) {
                if (chosen < 0 || (round.isReset(i) && !round.isReset(chosen))) chosen = i;
            }
            if (chosen >= 0) {
                round.setTargetX(round.getTokenX(chosen));
                float nextFall = 5 + (round.getLevel() - 1) * 0.75f;
                if (round.isReset(chosen) && round.getTokenY(chosen) + nextFall >= RustyRound.PLAYER_Y) {
                    int oldScore = round.getScore();
                    assertTrue(round.getMeter() < 1000);
                    round.advance(10);
                    assertEquals(1000, round.getMeter());
                    assertTrue(round.getScore() >= oldScore + 25);
                    caughtReset = true;
                    break;
                }
            }
            round.advance(10);
        }
        assertTrue(caughtReset);
        assertTrue(round.getScore() > 25);
    }

    @Test public void idleRoundEndsAndDifficultyIncreasesForActivePlayer() {
        RustyRound idle = new RustyRound(42);
        int elapsed = 0;
        while (!idle.isEnded() && elapsed < 20000) {
            idle.advance(50);
            elapsed += 50;
        }
        assertTrue("idle duration " + elapsed, elapsed >= 9000 && elapsed <= 15000);
        RustyRound active = new RustyRound(4);
        for (int tick = 0; tick < 1600 && !active.isEnded(); tick++) {
            if (active.getTokenCount() > 0) active.setTargetX(active.getTokenX(0));
            active.advance(10);
        }
        assertFalse(active.isEnded());
        assertEquals(2, active.getLevel());
        assertTrue(active.getScore() > 0);
    }
}
