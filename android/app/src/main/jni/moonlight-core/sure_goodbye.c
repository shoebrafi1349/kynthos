// Kynthos: makes sure the PC hears that the phone leaves.
//
// The core first waits for the PC to confirm everything sent before, and only then says goodbye. On a full link the
// confirmations are seconds late, the wait runs out and the goodbye is never sent. The PC then keeps sending the old
// stream until its own timeout (20 s, measured 2026-12-23), which keeps the link full while the phone tries to rejoin.
// The linker sends the core's calls here (--wrap in Android.mk), so the core itself stays unchanged.

#include <enet/enet.h>

#define SLOW_RTT_MS 1000
#define SLOW_LINGER_MS 200

int __real_gracefullyDisconnectEnetPeer(ENetHost* host, ENetPeer* peer, enet_uint32 lingerTimeoutMs);

int __wrap_gracefullyDisconnectEnetPeer(ENetHost* host, ENetPeer* peer, enet_uint32 lingerTimeoutMs) {
    if (peer->roundTripTime >= SLOW_RTT_MS && lingerTimeoutMs > SLOW_LINGER_MS) {
        // The confirmation cannot arrive in time anyway.
        lingerTimeoutMs = SLOW_LINGER_MS;
    }
    int result = __real_gracefullyDisconnectEnetPeer(host, peer, lingerTimeoutMs);
    if (result != 0) {
        // Not confirmed: say it once more without waiting. Does nothing when the goodbye itself already went out.
        enet_peer_disconnect_now(peer, 0);
    }
    return result;
}
