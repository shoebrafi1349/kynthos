package app.kynthos.home;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AddressCandidatesRaceTest {
    @Test
    public void noAnswerYetGivesMinusOne() {
        assertEquals(-1, AddressCandidates.firstAnswered(new boolean[] {false, false}));
    }

    @Test
    public void theFirstCandidateThatAnsweredWinsEvenWhenItIsListedLast() {
        assertEquals(1, AddressCandidates.firstAnswered(new boolean[] {false, true}));
    }

    @Test
    public void whenSeveralAnsweredTheListedOrderBreaksTheTie() {
        assertEquals(0, AddressCandidates.firstAnswered(new boolean[] {true, true}));
    }

    @Test
    public void earliestAnswerWinsEvenWhenListedLast() {
        // Candidate 1 finished at t=5, candidate 0 at t=18: both landed inside one polling tick.
        assertEquals(1, AddressCandidates.earliestAnswered(new boolean[] {true, true}, new long[] {18L, 5L}));
    }

    @Test
    public void anExactTieKeepsTheListedOrder() {
        assertEquals(0, AddressCandidates.earliestAnswered(new boolean[] {true, true}, new long[] {7L, 7L}));
    }

    @Test
    public void earliestIgnoresCandidatesThatDidNotAnswer() {
        assertEquals(2, AddressCandidates.earliestAnswered(new boolean[] {false, false, true},
                new long[] {1L, 2L, 99L}));
        assertEquals(-1, AddressCandidates.earliestAnswered(new boolean[] {false}, new long[] {1L}));
    }

    @Test
    public void allTrueNeedsEveryCandidateFinished() {
        assertTrue(AddressCandidates.allTrue(new boolean[] {true, true}));
        assertFalse(AddressCandidates.allTrue(new boolean[] {true, false}));
        assertTrue(AddressCandidates.allTrue(new boolean[] {}));
    }

    @Test
    public void learnedHomeAddressesArePinnedOnlyWhileTheCertificateIsKnown() {
        assertTrue(AddressCandidates.pinLearned(true, false));
        assertFalse(AddressCandidates.pinLearned(false, false));
        assertFalse(AddressCandidates.pinLearned(true, true));
    }
}
