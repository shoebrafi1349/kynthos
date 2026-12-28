package app.kynthos.home;

import android.content.Context;
import android.content.SharedPreferences;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Wake-on-LAN for the PC. The PC's MAC and broadcast addresses are saved every
 * time the TV reaches it (GET /pc/info), so they are known once it sleeps. The
 * magic packet is 6 bytes of 0xFF then the MAC 16 times, sent over UDP to the
 * broadcast address and to 255.255.255.255 on ports 9 and 7, a few times.
 */
final class KynthosWake {
    static final int[] PORTS = {9, 7};
    static final String LIMITED_BROADCAST = "255.255.255.255";
    private static final int REPEATS = 3;
    private static final long REPEAT_GAP_MS = 300;

    static final String LEGACY_PREFS = "kynthos_wake";
    private static final String KEY_MACS = "macs";
    private static final String KEY_BROADCAST = "broadcast";
    private static final String KEY_LAN = "lan_ips";
    private static final String KEY_TUNNEL = "tunnel_ip";
    private static final String KEY_CAN_WAKE = "pc_can_wake";
    private static final String KEY_CAN_WAKE_REASON = "pc_can_wake_reason";
    private static final String SEP = ",";

    private KynthosWake() {}

    /** The 102 byte magic packet for a MAC ("AA:BB:CC:DD:EE:FF", dashes or bare hex), or null when it is not a MAC. */
    static byte[] magicPacket(String mac) {
        byte[] m = parseMac(mac);
        if (m == null) return null;
        byte[] p = new byte[6 + 16 * 6];
        for (int i = 0; i < 6; i++) p[i] = (byte) 0xFF;
        for (int i = 0; i < 16; i++) System.arraycopy(m, 0, p, 6 + i * 6, 6);
        return p;
    }

    static byte[] parseMac(String mac) {
        if (mac == null) return null;
        String hex = mac.trim().replace(":", "").replace("-", "");
        if (hex.length() != 12) return null;
        byte[] out = new byte[6];
        for (int i = 0; i < 6; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) (hi * 16 + lo);
        }
        return out;
    }

    /** True for a dotted IPv4 address such as 192.168.1.255. */
    static boolean isIpv4(String s) {
        if (s == null) return false;
        String[] parts = s.trim().split("\\.", -1);
        if (parts.length != 4) return false;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) return false;
            for (int i = 0; i < p.length(); i++) if (!Character.isDigit(p.charAt(i))) return false;
            if (Integer.parseInt(p) > 255) return false;
        }
        return true;
    }

    /**
     * Where to send: the PC's own broadcast addresses, a guess of a.b.c.255 for
     * each home address when the PC did not tell, and always 255.255.255.255.
     */
    static List<String> targets(List<String> broadcast, List<String> lanIps) {
        Set<String> out = new LinkedHashSet<>();
        if (broadcast != null) for (String b : broadcast) if (isIpv4(b)) out.add(b.trim());
        if (out.isEmpty() && lanIps != null) {
            for (String ip : lanIps) {
                if (!isIpv4(ip)) continue;
                String t = ip.trim();
                out.add(t.substring(0, t.lastIndexOf('.') + 1) + "255");
            }
        }
        out.add(LIMITED_BROADCAST);
        return new ArrayList<>(out);
    }

    // ---- What is saved ----

    private static SharedPreferences prefs(Context c) {
        return prefsFor(c, KynthosPcs.inUseId(c));
    }

    private static SharedPreferences prefsFor(Context c, String pcId) {
        if (pcId == null || pcId.isEmpty()) return null;
        return c.getSharedPreferences(KynthosPcs.wakePrefsName(pcId), Context.MODE_PRIVATE);
    }

    /** Keeps what the PC just said; an empty list never wipes an address that was known. */
    static void remember(Context c, String pcId, List<String> macs, List<String> broadcast, List<String> lanIps) {
        SharedPreferences p = prefsFor(c, pcId);
        if (p == null) return;
        SharedPreferences.Editor e = p.edit();
        List<String> goodMacs = new ArrayList<>();
        if (macs != null) for (String m : macs) if (parseMac(m) != null) goodMacs.add(m.trim());
        if (!goodMacs.isEmpty()) e.putString(KEY_MACS, join(goodMacs));
        List<String> goodB = new ArrayList<>();
        if (broadcast != null) for (String b : broadcast) if (isIpv4(b)) goodB.add(b.trim());
        if (!goodB.isEmpty()) e.putString(KEY_BROADCAST, join(goodB));
        List<String> goodL = new ArrayList<>();
        if (lanIps != null) for (String l : lanIps) if (isIpv4(l)) goodL.add(l.trim());
        if (!goodL.isEmpty()) e.putString(KEY_LAN, join(goodL));
        e.apply();
    }

    static List<String> savedMacs(Context c) {
        return savedMacsFor(c, KynthosPcs.inUseId(c));
    }

    static List<String> savedMacsFor(Context c, String pcId) {
        SharedPreferences p = prefsFor(c, pcId);
        return p == null ? new ArrayList<>() : split(p.getString(KEY_MACS, ""));
    }

    /** True when a wake is possible: at least one MAC is known, and the PC has not said it cannot be woken. */
    static boolean canWake(Context c) {
        return canWakeFor(c, KynthosPcs.inUseId(c));
    }

    static boolean canWakeFor(Context c, String pcId) {
        List<String> macs = homeMacs(EndpointStore.adapters(c, pcId), savedMacsFor(c, pcId));
        return WakeRelay.canTry(!macs.isEmpty(), pcSaidCannot(c, pcId), WakeRelay.configured(c));
    }

    /** True only when the PC said (GET /pc/info canWake) that it cannot be woken from the phone; null never counts. */
    static boolean cannotWake(Context c) {
        return cannotWakeFor(c, KynthosPcs.inUseId(c));
    }

    static boolean cannotWakeFor(Context c, String pcId) {
        // The home server relay can wake a PC the phone cannot: "can't be woken" only when neither way exists.
        return pcSaidCannot(c, pcId) && !WakeRelay.configured(c);
    }

    private static boolean pcSaidCannot(Context c, String pcId) {
        SharedPreferences p = prefsFor(c, pcId);
        return p != null && Boolean.FALSE.equals(parseCanWake(p.getString(KEY_CAN_WAKE, null)));
    }

    /**
     * Where a wake can be sent from: the home network (a broadcast) or anywhere with the relay set up (it goes
     * through the home server). Use this, not {@link #onHomeNetwork}, to decide whether Wake is offered.
     */
    static boolean canReachForWake(Context c) {
        return onHomeNetwork(c) || WakeRelay.configured(c);
    }

    /** The reason word the PC gave with its answer (see PcInfo.canWakeReason), or "". */
    static String cannotWakeReason(Context c) {
        SharedPreferences p = prefs(c);
        return p == null ? "" : p.getString(KEY_CAN_WAKE_REASON, "");
    }

    /** Keeps what the PC said about waking: true, false or null (not known, which behaves as before). */
    static void rememberCanWake(Context c, String pcId, Boolean canWake, String reason) {
        SharedPreferences p = prefsFor(c, pcId);
        if (p == null) return;
        SharedPreferences.Editor e = p.edit();
        if (canWake == null) e.remove(KEY_CAN_WAKE).remove(KEY_CAN_WAKE_REASON);
        else e.putString(KEY_CAN_WAKE, canWake ? "true" : "false").putString(KEY_CAN_WAKE_REASON, reason == null ? "" : reason);
        e.apply();
    }

    /** "true" or "false" as saved; anything else is unknown (null). */
    static Boolean parseCanWake(String saved) {
        if ("true".equals(saved)) return Boolean.TRUE;
        if ("false".equals(saved)) return Boolean.FALSE;
        return null;
    }

    /** The PC's home-network addresses it last reported, in its own order (empty when none are known). */
    static List<String> savedLanIps(Context c) {
        return savedLanIpsFor(c, KynthosPcs.inUseId(c));
    }

    static List<String> savedLanIpsFor(Context c, String pcId) {
        SharedPreferences p = prefsFor(c, pcId);
        return p == null ? new ArrayList<>() : split(p.getString(KEY_LAN, ""));
    }

    /** Keeps the PC's away-from-home address (already checked by AddressCandidates); null never wipes it. */
    static void rememberTunnel(Context c, String pcId, String tunnelIp) {
        if (tunnelIp == null) return;
        SharedPreferences p = prefsFor(c, pcId);
        if (p != null) p.edit().putString(KEY_TUNNEL, tunnelIp).apply();
    }

    /** The PC's away-from-home address the app last reached it at, or null. */
    static String savedTunnel(Context c) {
        return savedTunnelFor(c, KynthosPcs.inUseId(c));
    }

    static String savedTunnelFor(Context c, String pcId) {
        SharedPreferences p = prefsFor(c, pcId);
        if (p == null) return null;
        String ip = p.getString(KEY_TUNNEL, "");
        return AddressCandidates.tunnel(ip, true);
    }

    static List<String> savedTargets(Context c) {
        return savedTargetsFor(c, KynthosPcs.inUseId(c));
    }

    static List<String> savedTargetsFor(Context c, String pcId) {
        SharedPreferences p = prefsFor(c, pcId);
        if (p == null) return targets(null, null);
        List<String> homeBroadcast = homeBroadcasts(EndpointStore.adapters(c, pcId));
        List<String> broadcast = homeBroadcast.isEmpty() ? split(p.getString(KEY_BROADCAST, "")) : homeBroadcast;
        return targets(broadcast, split(p.getString(KEY_LAN, "")));
    }

    /**
     * The MACs a phone may wake: only adapters whose role is {@code home} (a hotspot, tailscale or cable adapter
     * cannot be reached by a magic packet from a phone). With no roles known (an older PC) the old list stays.
     */
    static List<String> homeMacs(List<EndpointStore.Adapter> adapters, List<String> oldMacs) {
        if (adapters == null || adapters.isEmpty()) return oldMacs;
        List<String> out = new ArrayList<>();
        for (EndpointStore.Adapter a : adapters) {
            if (a != null && a.isHome() && parseMac(a.mac) != null && !out.contains(a.mac.trim())) out.add(a.mac.trim());
        }
        return out;
    }

    /** Broadcast addresses of the home adapters; empty when none are known. */
    static List<String> homeBroadcasts(List<EndpointStore.Adapter> adapters) {
        List<String> out = new ArrayList<>();
        if (adapters == null) return out;
        for (EndpointStore.Adapter a : adapters) {
            if (a != null && a.isHome() && isIpv4(a.broadcast) && !out.contains(a.broadcast.trim())) {
                out.add(a.broadcast.trim());
            }
        }
        return out;
    }

    /** Forgets the saved wake data (a re-pair must never wake the old PC). */
    static void forget(Context c) {
        SharedPreferences p = prefs(c);
        if (p != null) p.edit().clear().apply();
    }

    /** True when {@code other} is in the IPv4 subnet of {@code localIp}/{@code prefix} (1 to 32). */
    static boolean sameSubnet(String localIp, int prefix, String other) {
        if (prefix < 1 || prefix > 32) return false;
        int[] a = KynthosAddress.ipv4(localIp == null ? null : localIp.trim());
        int[] b = KynthosAddress.ipv4(other == null ? null : other.trim());
        if (a == null || b == null) return false;
        long x = ((long) a[0] << 24) | (a[1] << 16) | (a[2] << 8) | a[3];
        long y = ((long) b[0] << 24) | (b[1] << 16) | (b[2] << 8) | b[3];
        long mask = (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
        return (x & mask) == (y & mask);
    }

    /**
     * True when this device's own address ({@code localIp}/{@code prefix}) is on the subnet of one of the
     * PC's saved home addresses or of a saved broadcast address (the limited broadcast and the away
     * network's 100.64.0.0/10 never count). Nothing saved means not known to be home.
     */
    static boolean onSavedSubnet(String localIp, int prefix, List<String> lanIps, List<String> broadcasts) {
        if (KynthosAddress.isAwayNetwork(localIp)) return false;
        if (lanIps != null) {
            for (String ip : lanIps) {
                if (!KynthosAddress.isAwayNetwork(ip) && sameSubnet(localIp, prefix, ip)) return true;
            }
        }
        if (broadcasts != null) {
            for (String b : broadcasts) {
                if (!LIMITED_BROADCAST.equals(b == null ? null : b.trim()) && sameSubnet(localIp, prefix, b)) return true;
            }
        }
        return false;
    }

    /**
     * The home addresses to compare the phone's network with. A fresh install has heard nothing from the
     * PC yet (no saved home or broadcast address), so it would say "Away from home" on the home Wi-Fi. Until
     * the PC has reported, the home address the phone was paired with stands in (a tunnel or a name never
     * counts, only a private home address does).
     */
    static List<String> lanOrPaired(List<String> savedLan, List<String> savedBroadcast, String host, String altHost) {
        boolean heardFromPc = (savedLan != null && !savedLan.isEmpty())
                || (savedBroadcast != null && !savedBroadcast.isEmpty());
        if (heardFromPc) return savedLan == null ? new ArrayList<String>() : savedLan;
        List<String> paired = new ArrayList<>();
        paired.add(host);
        paired.add(altHost);
        return AddressCandidates.lan(paired, true);
    }

    /**
     * True when the ACTIVE network is Wi-Fi or Ethernet and its IPv4 subnet holds one of the PC's saved
     * home addresses (or a saved broadcast address): the one place a wake packet can reach the PC. On
     * mobile data, a VPN or another Wi-Fi a wake packet goes nowhere. The one rule for phone and TV.
     */
    static boolean onHomeNetwork(Context c) {
        return onHomeNetworkFor(c, KynthosPcs.inUseId(c), KynthosConfig.savedHost(c), KynthosConfig.savedAltHost(c));
    }

    static boolean onHomeNetworkFor(Context c, String pcId, String host, String altHost) {
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            android.net.Network active = cm.getActiveNetwork();
            if (active == null) return false;
            android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            if (caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) {
                // An always-on VPN is the active network: look through it to the Wi-Fi or Ethernet under it.
                active = physicalHomeNetwork(cm);
                caps = active == null ? null : cm.getNetworkCapabilities(active);
            }
            if (active == null || caps == null || !isWifiOrEthernet(caps)) return false;
            android.net.LinkProperties lp = cm.getLinkProperties(active);
            if (lp == null) return false;
            SharedPreferences p = prefsFor(c, pcId);
            if (p == null) return false;
            List<String> broadcast = split(p.getString(KEY_BROADCAST, ""));
            List<String> lan = lanOrPaired(split(p.getString(KEY_LAN, "")), broadcast, host, altHost);
            for (android.net.LinkAddress la : lp.getLinkAddresses()) {
                if (!(la.getAddress() instanceof java.net.Inet4Address)) continue;
                if (onSavedSubnet(la.getAddress().getHostAddress(), la.getPrefixLength(), lan, broadcast)) return true;
            }
        } catch (RuntimeException e) {
            return false; // cannot tell: Wake is not offered
        }
        return false;
    }

    /** True when the named PC did not answer, can be woken, and is on this home network. */
    static boolean asleepFor(Context c, String pcId, KynthosConfig cfg) {
        String host = cfg == null ? KynthosConfig.savedHostFor(c, pcId) : cfg.host;
        String alt = cfg == null ? KynthosConfig.savedAltHostFor(c, pcId) : cfg.altHost;
        return KynthosPcState.asleep(false, canWakeFor(c, pcId),
                onHomeNetworkFor(c, pcId, host, alt) || WakeRelay.configured(c));
    }

    private static boolean isWifiOrEthernet(android.net.NetworkCapabilities caps) {
        return caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET);
    }

    /** The Wi-Fi or Ethernet network that is not itself a VPN, or null. */
    private static android.net.Network physicalHomeNetwork(android.net.ConnectivityManager cm) {
        for (android.net.Network n : cm.getAllNetworks()) {
            android.net.NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c != null && isWifiOrEthernet(c) && !c.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) {
                return n;
            }
        }
        return null;
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) {
            if (sb.length() > 0) sb.append(SEP);
            sb.append(s);
        }
        return sb.toString();
    }

    private static List<String> split(String s) {
        List<String> out = new ArrayList<>();
        if (s == null || s.isEmpty()) return out;
        for (String p : s.split(SEP)) if (!p.trim().isEmpty()) out.add(p.trim());
        return out;
    }

    // ---- Sending ----

    /** Blocks for about a second. Call off the UI thread. Returns the number of packets sent. */
    static int send(Context c) {
        return send(c, KynthosPcs.inUseId(c));
    }

    /** Wakes the named PC: only its home adapters' MACs and broadcasts (the old lists when it named no roles). */
    static int send(Context c, String pcId) {
        // The relay request goes out beside the direct packets: at home both are tried, away only the relay can work.
        final boolean[] relayOk = {false};
        Thread relay = null;
        boolean relaySet = WakeRelay.configured(c);
        android.util.Log.i("KynthosWake", "send pc=" + pcId + " relayConfigured=" + relaySet);
        if (relaySet) {
            KynthosPcs.Pc pc = KynthosPcs.find(c, pcId);
            final String name = pc == null ? null : pc.name;
            relay = new Thread(() -> relayOk[0] = WakeRelay.wake(c, pcId, name), "kynthos-wake-relay");
            relay.start();
        }
        List<String> macs = homeMacs(EndpointStore.adapters(c, pcId), savedMacsFor(c, pcId));
        int sent = send(macs, savedTargetsFor(c, pcId));
        if (relay != null) {
            try {
                relay.join(8_000);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            if (relayOk[0]) sent++;
            android.util.Log.i("KynthosWake", "relay result ok=" + relayOk[0]);
        }
        android.util.Log.i("KynthosWake", "send done, total=" + sent);
        return sent;
    }

    static int send(List<String> macs, List<String> targets) {
        int sent = 0;
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            for (int round = 0; round < REPEATS; round++) {
                for (String mac : macs) {
                    byte[] packet = magicPacket(mac);
                    if (packet == null) continue;
                    for (String target : targets) {
                        for (int port : PORTS) {
                            try {
                                socket.send(new DatagramPacket(packet, packet.length, InetAddress.getByName(target), port));
                                sent++;
                            } catch (Exception ignored) {
                                // One bad address must not stop the others.
                            }
                        }
                    }
                }
                if (round < REPEATS - 1) {
                    try { Thread.sleep(REPEAT_GAP_MS); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                }
            }
        } catch (Exception ignored) {
            // No network at all: the caller's poll will fail and say so.
        }
        return sent;
    }
}
