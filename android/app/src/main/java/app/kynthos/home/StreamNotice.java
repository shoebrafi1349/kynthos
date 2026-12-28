package app.kynthos.home;

/**
 * The plain sentences about the connection (round 81): a weak Wi-Fi link, Tailscale left on at home, and the away
 * speed cap. They show on the Quality card, and the Connection page's "What this means" uses the matching longer
 * text. Pure logic with no Android types.
 */
final class StreamNotice {
    /** At or above this average loss on Wi-Fi the link counts as weak. */
    static final float WEAK_LOSS_PERCENT = 2f;

    enum Tone { OK, WARN, BAD }

    final Tone tone;
    final String text;

    private StreamNotice(Tone tone, String text) {
        this.tone = tone;
        this.text = text;
    }

    /**
     * The sentence for this connection, or null when there is nothing to add.
     *
     * @param netKey      home, away or mobile
     * @param vpnAtHome   Tailscale (a VPN) is on while the phone is on the home network
     * @param lossPercent the average loss measured on this network, or -1 when never measured
     */
    static StreamNotice of(String netKey, boolean vpnAtHome, float lossPercent) {
        boolean wifi = "home".equals(netKey) || "away".equals(netKey);
        if (wifi && lossPercent >= WEAK_LOSS_PERCENT) {
            return new StreamNotice(Tone.BAD, "The Wi-Fi is weak here and packets are being lost. Auto keeps the picture "
                    + "small so it stays smooth. Move closer to the router, or switch to the 5 GHz network.");
        }
        if ("away".equals(netKey)) {
            return new StreamNotice(Tone.WARN, "You are away from home. Quality is capped by your home upload speed.");
        }
        if (vpnAtHome && "home".equals(netKey)) {
            return new StreamNotice(Tone.OK, "Tailscale is on, but you are home. Using the direct home route, "
                    + "so you keep the full picture.");
        }
        return null;
    }

    /** The longer "What this means" text for the two cases that change it, or null to keep the usual text. */
    static String means(String netKey, boolean vpnAtHome, float lossPercent) {
        StreamNotice n = of(netKey, vpnAtHome, lossPercent);
        if (n == null) return null;
        if (n.tone == Tone.BAD) {
            return "The signal is weak and packets are getting lost. Moving closer to the router or switching to 5 GHz "
                    + "helps more than any setting.";
        }
        if (n.tone == Tone.OK) {
            return "Tailscale is switched on, but you are at home, so Kynthos goes straight to the PC.";
        }
        return null;
    }
}
