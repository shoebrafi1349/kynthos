package app.kynthos.home;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** "laptop" only for laptops. */
public class PcWordTest {
    @Test
    public void laptopKeepsItsWords() {
        assertEquals("Waking your laptop", PcWord.apply("Waking your laptop", true));
    }

    @Test
    public void desktopSaysPc() {
        assertEquals("Waking your PC", PcWord.apply("Waking your laptop", false));
        assertEquals("PC and TV are waking up", PcWord.apply("Laptop and TV are waking up", false));
        assertEquals("The PC is going to sleep", PcWord.apply("The laptop is going to sleep", false));
    }

    @Test
    public void failMessageIsWordedPerKind() {
        FailCopy c = FailCopy.forError(-408, 0, "", "Game").localized(false);
        assertEquals("Your PC did not answer", c.title);
        assertEquals("The PC is on and awake", c.checks.get(0));
        assertEquals("Your PC did not answer", FailCopy.forError(-408, 0, "", "Game").localized(true).title);
    }
}
