package app.kynthos.stream.computers;

import java.io.IOException;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

import app.kynthos.stream.LimeLog;
import app.kynthos.stream.binding.PlatformBinding;
import app.kynthos.stream.nvstream.NvConnection;
import app.kynthos.stream.nvstream.http.ComputerDetails;
import app.kynthos.stream.nvstream.http.NvApp;
import app.kynthos.stream.nvstream.http.NvHTTP;
import app.kynthos.stream.nvstream.http.PairingManager;
import app.kynthos.stream.utils.CacheHelper;
import app.kynthos.stream.utils.NetHelper;
import app.kynthos.stream.utils.ServerHelper;

import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;

import org.xmlpull.v1.XmlPullParserException;

public class ComputerManagerService extends Service {
    private static final int SERVERINFO_POLLING_PERIOD_MS = 1500;
    private static final int APPLIST_POLLING_PERIOD_MS = 30000;
    private static final int APPLIST_FAILED_POLLING_RETRY_MS = 2000;
    private static final int OFFLINE_POLL_TRIES = 3;
    private static final int INITIAL_POLL_TRIES = 2;
    private static final int EMPTY_LIST_THRESHOLD = 3;
    private static final int POLL_DATA_TTL_MS = 30000;

    private final ComputerManagerBinder binder = new ComputerManagerBinder();

    private ComputerDatabaseManager dbManager;
    private final AtomicInteger dbRefCount = new AtomicInteger(0);

    private IdentityManager idManager;
    private final LinkedList<PollingTuple> pollingTuples = new LinkedList<>();
    private ComputerManagerListener listener = null;
    private final AtomicInteger activePolls = new AtomicInteger(0);
    private boolean pollingActive = false;

    private ConnectivityManager.NetworkCallback networkCallback;

    // Returns true if the details object was modified
    private boolean runPoll(ComputerDetails details, boolean newPc, int offlineCount) throws InterruptedException {
        if (!getLocalDatabaseReference()) {
            return false;
        }

        final int pollTriesBeforeOffline = details.state == ComputerDetails.State.UNKNOWN ?
                INITIAL_POLL_TRIES : OFFLINE_POLL_TRIES;

        activePolls.incrementAndGet();

        // Poll the machine
        try {
            if (!pollComputer(details)) {
                if (!newPc && offlineCount < pollTriesBeforeOffline) {
                    // Return without calling the listener
                    releaseLocalDatabaseReference();
                    return false;
                }

                details.state = ComputerDetails.State.OFFLINE;
            }
        } catch (InterruptedException e) {
            releaseLocalDatabaseReference();
            throw e;
        } finally {
            activePolls.decrementAndGet();
        }

        // If it's online, update our persistent state
        if (details.state == ComputerDetails.State.ONLINE) {
            ComputerDetails existingComputer = dbManager.getComputerByUUID(details.uuid);

            // Check if it's in the database because it could have been
            // removed after this was issued
            if (!newPc && existingComputer == null) {
                // It's gone
                releaseLocalDatabaseReference();
                return false;
            }

            // If we already have an entry for this computer in the DB, we must
            // combine the existing data with this new data (which may be partially available
            // due to detecting the PC via mDNS) without the saved external address. If we
            // write to the DB without doing this first, we can overwrite our existing data.
            if (existingComputer != null) {
                existingComputer.update(details);
                dbManager.updateComputer(existingComputer);
            }
            else {
                dbManager.updateComputer(details);
            }
        }

        // Don't call the listener if this is a failed lookup of a new PC
        if ((!newPc || details.state == ComputerDetails.State.ONLINE) && listener != null) {
            listener.notifyComputerUpdated(details);
        }

        releaseLocalDatabaseReference();
        return true;
    }

    private Thread createPollingThread(final PollingTuple tuple) {
        Thread t = new Thread() {
            @Override
            public void run() {

                int offlineCount = 0;
                while (!isInterrupted() && pollingActive && tuple.thread == this) {
                    try {
                        // Only allow one request to the machine at a time
                        synchronized (tuple.networkLock) {
                            // Check if this poll has modified the details
                            if (!runPoll(tuple.computer, false, offlineCount)) {
                                LimeLog.warning(tuple.computer.name + " is offline (try " + offlineCount + ")");
                                offlineCount++;
                            } else {
                                tuple.lastSuccessfulPollMs = SystemClock.elapsedRealtime();
                                offlineCount = 0;
                            }
                        }

                        // Wait until the next polling interval
                        Thread.sleep(SERVERINFO_POLLING_PERIOD_MS);
                    } catch (InterruptedException e) {
                        break;
                    }
                }
            }
        };
        t.setName("Polling thread for " + tuple.computer.name);
        return t;
    }

    public class ComputerManagerBinder extends Binder {
        public void startPolling(ComputerManagerListener listener) {
            // Polling is active
            pollingActive = true;

            // Set the listener
            ComputerManagerService.this.listener = listener;

            synchronized (pollingTuples) {
                for (PollingTuple tuple : pollingTuples) {
                    // Enforce the poll data TTL
                    if (SystemClock.elapsedRealtime() - tuple.lastSuccessfulPollMs > POLL_DATA_TTL_MS) {
                        LimeLog.info("Timing out polled state for "+tuple.computer.name);
                        tuple.computer.state = ComputerDetails.State.UNKNOWN;
                    }

                    // Report this computer initially
                    listener.notifyComputerUpdated(tuple.computer);

                    // This polling thread might already be there
                    if (tuple.thread == null) {
                        tuple.thread = createPollingThread(tuple);
                        tuple.thread.start();
                    }
                }
            }
        }

        public void waitForReady() {
        }

        public void waitForPollingStopped() {
            while (activePolls.get() != 0) {
                try {
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    e.printStackTrace();

                    // InterruptedException clears the thread's interrupt status. Since we can't
                    // handle that here, we will re-interrupt the thread to set the interrupt
                    // status back to true.
                    Thread.currentThread().interrupt();
                }
            }
        }

        public boolean addComputerBlocking(ComputerDetails fakeDetails) throws InterruptedException {
            return ComputerManagerService.this.addComputerBlocking(fakeDetails);
        }

        public void removeComputer(ComputerDetails computer) {
            ComputerManagerService.this.removeComputer(computer);
        }

        public void stopPolling() {
            // Just call the unbind handler to cleanup
            ComputerManagerService.this.onUnbind(null);
        }

        public ApplistPoller createAppListPoller(ComputerDetails computer) {
            return new ApplistPoller(computer);
        }

        public String getUniqueId() {
            return idManager.getUniqueId();
        }

        public ComputerDetails getComputer(String uuid) {
            synchronized (pollingTuples) {
                for (PollingTuple tuple : pollingTuples) {
                    if (uuid.equals(tuple.computer.uuid)) {
                        return tuple.computer;
                    }
                }
            }

            return null;
        }

        public void invalidateStateForComputer(String uuid) {
            synchronized (pollingTuples) {
                for (PollingTuple tuple : pollingTuples) {
                    if (uuid.equals(tuple.computer.uuid)) {
                        // We need the network lock to prevent a concurrent poll
                        // from wiping this change out
                        synchronized (tuple.networkLock) {
                            tuple.computer.state = ComputerDetails.State.UNKNOWN;
                        }
                    }
                }
            }
        }
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // Stop polling
        pollingActive = false;
        synchronized (pollingTuples) {
            for (PollingTuple tuple : pollingTuples) {
                if (tuple.thread != null) {
                    // Interrupt and remove the thread
                    tuple.thread.interrupt();
                    tuple.thread = null;
                }
            }
        }

        // Remove the listener
        listener = null;

        return false;
    }

    /**
     * Starts a fresh poll of every computer right away (a network came or went). States are left alone:
     * the polls themselves decide whether a PC answers, so toggling Tailscale cannot flap every PC offline.
     */
    private void repollAll() {
        synchronized (pollingTuples) {
            if (!pollingActive) {
                return;
            }
            for (PollingTuple tuple : pollingTuples) {
                Thread old = tuple.thread;
                if (old == null) {
                    continue;
                }
                tuple.thread = createPollingThread(tuple);
                tuple.thread.start();
                old.interrupt(); // its loop ends because tuple.thread is no longer this thread
            }
        }
    }

    private void addTuple(ComputerDetails details) {
        synchronized (pollingTuples) {
            for (PollingTuple tuple : pollingTuples) {
                // Check if this is the same computer
                if (tuple.computer.uuid.equals(details.uuid)) {
                    // Update the saved computer with potentially new details
                    tuple.computer.update(details);

                    // Start a polling thread if polling is active
                    if (pollingActive && tuple.thread == null) {
                        tuple.thread = createPollingThread(tuple);
                        tuple.thread.start();
                    }

                    // Found an entry so we're done
                    return;
                }
            }

            // If we got here, we didn't find an entry
            PollingTuple tuple = new PollingTuple(details, null);
            if (pollingActive) {
                tuple.thread = createPollingThread(tuple);
            }
            pollingTuples.add(tuple);
            if (tuple.thread != null) {
                tuple.thread.start();
            }
        }
    }

    public boolean addComputerBlocking(ComputerDetails fakeDetails) throws InterruptedException {
        // Block while we try to fill the details

        // We cannot use runPoll() here because it will attempt to persist the state of the machine
        // in the database, which would be bad because we don't have our pinned cert loaded yet.
        if (pollComputer(fakeDetails)) {
            // See if we have record of this PC to pull its pinned cert
            synchronized (pollingTuples) {
                for (PollingTuple tuple : pollingTuples) {
                    if (tuple.computer.uuid.equals(fakeDetails.uuid)) {
                        fakeDetails.serverCert = tuple.computer.serverCert;
                        break;
                    }
                }
            }

            // Poll again, possibly with the pinned cert, to get accurate pairing information.
            // This will insert the host into the database too.
            runPoll(fakeDetails, true, 0);
        }

        // If the machine is reachable, it was successful
        if (fakeDetails.state == ComputerDetails.State.ONLINE) {
            LimeLog.info("New PC ("+fakeDetails.name+") is UUID "+fakeDetails.uuid);

            // Start a polling thread for this machine
            addTuple(fakeDetails);
            return true;
        }
        else {
            return false;
        }
    }

    public void removeComputer(ComputerDetails computer) {
        if (!getLocalDatabaseReference()) {
            return;
        }

        // Remove it from the database
        dbManager.deleteComputer(computer);

        synchronized (pollingTuples) {
            // Remove the computer from the computer list
            for (PollingTuple tuple : pollingTuples) {
                if (tuple.computer.uuid.equals(computer.uuid)) {
                    if (tuple.thread != null) {
                        // Interrupt the thread on this entry
                        tuple.thread.interrupt();
                        tuple.thread = null;
                    }
                    pollingTuples.remove(tuple);
                    break;
                }
            }
        }

        releaseLocalDatabaseReference();
    }

    private boolean getLocalDatabaseReference() {
        if (dbRefCount.get() == 0) {
            return false;
        }

        dbRefCount.incrementAndGet();
        return true;
    }

    private void releaseLocalDatabaseReference() {
        if (dbRefCount.decrementAndGet() == 0) {
            dbManager.close();
        }
    }

    private ComputerDetails tryPollIp(ComputerDetails details, ComputerDetails.AddressTuple address) {
        return tryPollIp(details, address, false);
    }

    /**
     * {@code pinnedOnly}: the address is not trusted yet (the home-network address), so the answer is
     * taken only from HTTPS pinned to the known certificate, with no plain-HTTP request or fallback.
     */
    private ComputerDetails tryPollIp(ComputerDetails details, ComputerDetails.AddressTuple address, boolean pinnedOnly) {
        try {
            // If the current address's port number matches the active address's port number, we can also assume
            // the HTTPS port will also match. This assumption is currently safe because Sunshine sets all ports
            // as offsets from the base HTTP port and doesn't allow custom HttpsPort responses for WAN vs LAN.
            boolean portMatchesActiveAddress = details.state == ComputerDetails.State.ONLINE &&
                    details.activeAddress != null && address.port == details.activeAddress.port;

            // A pinned-only poll needs the known HTTPS port: learning it would be a plain request.
            int httpsPort = pinnedOnly ? details.httpsPort : (portMatchesActiveAddress ? details.httpsPort : 0);
            NvHTTP http = new NvHTTP(address, httpsPort, idManager.getUniqueId(), details.serverCert,
                    PlatformBinding.getCryptoProvider(ComputerManagerService.this));

            // If this PC is currently online at this address, extend the timeouts to allow more time for the PC to respond.
            boolean isLikelyOnline = details.state == ComputerDetails.State.ONLINE && address.equals(details.activeAddress);

            ComputerDetails newDetails = pinnedOnly ? http.getComputerDetailsPinnedOnly(isLikelyOnline)
                    : http.getComputerDetails(isLikelyOnline);

            // Check if this is the PC we expected
            if (newDetails.uuid == null) {
                LimeLog.severe("Polling returned no UUID!");
                return null;
            }
            // details.uuid can be null on initial PC add: then the PC it is bound to (if it saved a uuid) decides
            else if (!app.kynthos.home.PollTargets.answerMatches(details.uuid,
                    details.kynthosPcId == null ? null : app.kynthos.home.PollTargets.savedUuid(this, details.kynthosPcId),
                    newDetails.uuid)) {
                // We got the wrong PC!
                LimeLog.info("Polling returned the wrong PC!");
                return null;
            }

            return newDetails;
        } catch (XmlPullParserException e) {
            e.printStackTrace();
            return null;
        } catch (IOException e) {
            return null;
        }
    }

    private static class ParallelPollTuple {
        public ComputerDetails.AddressTuple address;
        public ComputerDetails existingDetails;
        /** True for the home-network address: only pinned HTTPS may answer (see tryPollIp). */
        public boolean pinnedOnly;

        public boolean complete;
        /** When the poll finished (System.nanoTime), so the race picks the earliest answer, not the first listed. */
        public long finishedAtNanos;
        public Thread pollingThread;
        public ComputerDetails returnedDetails;

        public ParallelPollTuple(ComputerDetails.AddressTuple address, ComputerDetails existingDetails) {
            this.address = address;
            this.existingDetails = existingDetails;
        }

        public void interrupt() {
            if (pollingThread != null) {
                pollingThread.interrupt();
            }
        }
    }

    private void startParallelPollThread(ParallelPollTuple tuple, HashSet<ComputerDetails.AddressTuple> uniqueAddresses) {
        // Don't bother starting a polling thread for an address that doesn't exist
        // or if the address has already been polled with an earlier tuple
        // A pinned-only tuple does not claim the address: the same number polled normally by a later
        // tuple (local, manual) must still get its own, less strict, attempt.
        if (tuple.address == null || (!tuple.pinnedOnly && !uniqueAddresses.add(tuple.address))) {
            tuple.complete = true;
            tuple.returnedDetails = null;
            return;
        }

        tuple.pollingThread = new Thread() {
            @Override
            public void run() {
                long startedMs = System.currentTimeMillis();
                ComputerDetails details = null;
                try {
                    details = tryPollIp(tuple.existingDetails, tuple.address, tuple.pinnedOnly);
                    LimeLog.info("Poll candidate " + tuple.address + (tuple.pinnedOnly ? " (pinned)" : "")
                            + (details != null ? " answered" : " failed") + " in "
                            + (System.currentTimeMillis() - startedMs) + " ms");
                } finally {
                    // Always finish, even when the poll threw: a tuple left incomplete would hold the race for ever.
                    synchronized (tuple) {
                        tuple.finishedAtNanos = System.nanoTime();
                        tuple.complete = true; // Done
                        tuple.returnedDetails = details; // Polling result

                        tuple.notify();
                    }
                }
            }
        };
        tuple.pollingThread.setName("Parallel Poll - "+tuple.address+" - "+tuple.existingDetails.name);
        tuple.pollingThread.start();
    }

    /**
     * The Kynthos PC this computer belongs to: the one it was bound to while being added, else the PC whose
     * saved host uuid matches the computer's. Null when none matches: such a computer is polled only at its
     * own stored addresses and never at a Kynthos PC's.
     */
    private String kynthosPcIdFor(ComputerDetails details) {
        if (details.kynthosPcId != null && !details.kynthosPcId.isEmpty()) {
            return details.kynthosPcId;
        }
        return app.kynthos.home.PollTargets.pcIdFor(this, details.uuid);
    }

    /**
     * The PC's home-network address when this device is on that network, else null. Tried before every
     * other address so a stream at home goes straight to the PC, not through the away-from-home tunnel.
     */
    private ComputerDetails.AddressTuple homeNetworkAddress(ComputerDetails details, String pcId) {
        // No pinned certificate (or no known HTTPS port): no request at all to this address.
        if (pcId == null || !NvHTTP.pinnedPollPossible(details.serverCert, details.httpsPort)) {
            return null;
        }
        String ip = app.kynthos.home.HomeRoute.lanAddressFor(this, pcId);
        if (ip == null) {
            return null;
        }
        int port = details.manualAddress != null ? details.manualAddress.port
                : details.localAddress != null ? details.localAddress.port
                : NvHTTP.DEFAULT_HTTP_PORT;
        return new ComputerDetails.AddressTuple(ip, port);
    }

    private int learnedPort(ComputerDetails details) {
        return details.manualAddress != null ? details.manualAddress.port
                : details.localAddress != null ? details.localAddress.port
                : NvHTTP.DEFAULT_HTTP_PORT;
    }

    /**
     * The addresses the PC's authenticated API answers named (home addresses, then the tunnel one), as
     * poll tuples. They are also written into the computer record (local, remote) so the next poll and
     * the saved record carry them even when the only saved address is stale.
     */
    private List<ParallelPollTuple> learnedTuples(ComputerDetails details, app.kynthos.home.PollTargets.Plan plan) {
        List<ParallelPollTuple> out = new ArrayList<>();
        if (plan == null) {
            return out; // not a Kynthos PC: its own stored addresses only
        }
        int port = learnedPort(details);
        List<String> lan = app.kynthos.home.HomeRoute.withGateways(plan.lan, this);
        // Pinned like the home address while the certificate is known, so an unpinned plain-HTTP answer
        // cannot win the race against it (dashboard 47b54313).
        boolean pin = app.kynthos.home.AddressCandidates.pinLearned(
                NvHTTP.pinnedPollPossible(details.serverCert, details.httpsPort), false);
        for (String ip : lan) {
            ParallelPollTuple t = new ParallelPollTuple(new ComputerDetails.AddressTuple(ip, port), details);
            t.pinnedOnly = pin;
            out.add(t);
        }
        if (!lan.isEmpty()) {
            details.localAddress = new ComputerDetails.AddressTuple(lan.get(0), port);
        }
        if (plan.tunnel != null) {
            ComputerDetails.AddressTuple t = new ComputerDetails.AddressTuple(plan.tunnel, port);
            out.add(new ParallelPollTuple(t, details));
            if (details.remoteAddress == null) {
                details.remoteAddress = t;
            }
        }
        return out;
    }

    /** The first tuple of the group that answered, waiting until one does or all are done (null then). */
    private static ParallelPollTuple firstAnswered(List<ParallelPollTuple> group) throws InterruptedException {
        int n = group.size();
        while (true) {
            boolean[] complete = new boolean[n];
            boolean[] answered = new boolean[n];
            long[] finishedAt = new long[n];
            for (int i = 0; i < n; i++) {
                ParallelPollTuple t = group.get(i);
                synchronized (t) {
                    complete[i] = t.complete;
                    answered[i] = t.complete && t.returnedDetails != null;
                    finishedAt[i] = t.finishedAtNanos;
                }
            }
            int index = app.kynthos.home.AddressCandidates.earliestAnswered(answered, finishedAt);
            if (index >= 0) {
                return group.get(index);
            }
            if (app.kynthos.home.AddressCandidates.allTrue(complete)) {
                return null;
            }
            Thread.sleep(20);
        }
    }

    private ComputerDetails parallelPollPc(ComputerDetails details) throws InterruptedException {
        String pcId = kynthosPcIdFor(details);
        app.kynthos.home.PollTargets.Plan plan = app.kynthos.home.PollTargets.plan(this, pcId);
        ParallelPollTuple homeInfo = new ParallelPollTuple(homeNetworkAddress(details, pcId), details);
        homeInfo.pinnedOnly = true;
        // Learned from the PC's own API: tried right after the home address, before any saved address,
        // so a stale saved one cannot hold them back (they are all polled in parallel).
        List<ParallelPollTuple> learned = learnedTuples(details, plan);
        ParallelPollTuple localInfo = new ParallelPollTuple(details.localAddress, details);
        ParallelPollTuple manualInfo = new ParallelPollTuple(details.manualAddress, details);
        ParallelPollTuple remoteInfo = new ParallelPollTuple(details.remoteAddress, details);
        ParallelPollTuple ipv6Info = new ParallelPollTuple(details.ipv6Address, details);

        // These must be started in order of precedence for the deduplication algorithm
        // to result in the correct behavior.
        HashSet<ComputerDetails.AddressTuple> uniqueAddresses = new HashSet<>();
        startParallelPollThread(homeInfo, uniqueAddresses);
        for (ParallelPollTuple t : learned) {
            startParallelPollThread(t, uniqueAddresses);
        }
        startParallelPollThread(localInfo, uniqueAddresses);
        startParallelPollThread(manualInfo, uniqueAddresses);
        startParallelPollThread(remoteInfo, uniqueAddresses);
        startParallelPollThread(ipv6Info, uniqueAddresses);

        try {
            // The home addresses race: the first to answer wins, so a PC reachable both over Wi-Fi and over a
            // cable gets the faster path instead of whichever it listed first (2026-11-28: .28 answered in
            // 17 ms, .13 in 1035 ms, and .13 still won). The away-from-home tunnel address stays a fallback.
            String tunnelIp = plan == null ? null : plan.tunnel;
            List<ParallelPollTuple> homeRace = new ArrayList<>();
            List<ParallelPollTuple> tunnelTuples = new ArrayList<>();
            homeRace.add(homeInfo);
            for (ParallelPollTuple t : learned) {
                if (tunnelIp != null && t.address != null && tunnelIp.equals(t.address.address)) {
                    tunnelTuples.add(t);
                } else {
                    homeRace.add(t);
                }
            }
            ParallelPollTuple raceWinner = firstAnswered(homeRace);
            if (raceWinner != null) {
                raceWinner.returnedDetails.activeAddress = raceWinner.address;
                LimeLog.info("Home address race won by " + raceWinner.address);
                return raceWinner.returnedDetails;
            }

            // The away-from-home tunnel address the PC's API named
            for (ParallelPollTuple t : tunnelTuples) {
                synchronized (t) {
                    while (!t.complete) {
                        t.wait();
                    }

                    if (t.returnedDetails != null) {
                        t.returnedDetails.activeAddress = t.address;
                        return t.returnedDetails;
                    }
                }
            }

            // Check local next
            synchronized (localInfo) {
                while (!localInfo.complete) {
                    localInfo.wait();
                }

                if (localInfo.returnedDetails != null) {
                    localInfo.returnedDetails.activeAddress = localInfo.address;
                    return localInfo.returnedDetails;
                }
            }

            // Now manual
            synchronized (manualInfo) {
                while (!manualInfo.complete) {
                    manualInfo.wait();
                }

                if (manualInfo.returnedDetails != null) {
                    manualInfo.returnedDetails.activeAddress = manualInfo.address;
                    return manualInfo.returnedDetails;
                }
            }

            // Now remote IPv4
            synchronized (remoteInfo) {
                while (!remoteInfo.complete) {
                    remoteInfo.wait();
                }

                if (remoteInfo.returnedDetails != null) {
                    remoteInfo.returnedDetails.activeAddress = remoteInfo.address;
                    return remoteInfo.returnedDetails;
                }
            }

            // Now global IPv6
            synchronized (ipv6Info) {
                while (!ipv6Info.complete) {
                    ipv6Info.wait();
                }

                if (ipv6Info.returnedDetails != null) {
                    ipv6Info.returnedDetails.activeAddress = ipv6Info.address;
                    return ipv6Info.returnedDetails;
                }
            }
        } finally {
            // Stop any further polling if we've found a working address or we've been
            // interrupted by an attempt to stop polling.
            homeInfo.interrupt();
            for (ParallelPollTuple t : learned) {
                t.interrupt();
            }
            localInfo.interrupt();
            manualInfo.interrupt();
            remoteInfo.interrupt();
            ipv6Info.interrupt();
        }

        return null;
    }

    private boolean pollComputer(ComputerDetails details) throws InterruptedException {
        // Poll all addresses in parallel to speed up the process
        // A PC being added is polled once before it has a name (addComputerBlocking). That is a probe of the
        // same laptop, not a second record: the saved list is keyed by UUID and holds one entry per PC.
        LimeLog.info("Starting parallel poll for "+(details.name != null ? details.name : "new PC, not yet identified")+" ("+details.localAddress +", "+details.remoteAddress +", "+details.manualAddress+", "+details.ipv6Address+")");
        ComputerDetails polledDetails = parallelPollPc(details);
        LimeLog.info("Parallel poll for "+details.name+" returned address: "
                + (polledDetails != null ? polledDetails.activeAddress : null));

        if (polledDetails != null) {
            details.update(polledDetails);
            return true;
        }
        else {
            return false;
        }
    }

    @Override
    public void onCreate() {
        // Lookup or generate this device's UID
        idManager = new IdentityManager(this);

        // Initialize the DB
        dbManager = new ComputerDatabaseManager(this);
        dbRefCount.set(1);

        // Grab known machines into our computer list
        if (!getLocalDatabaseReference()) {
            return;
        }

        for (ComputerDetails computer : dbManager.getAllComputers()) {
            // Add tuples for each computer
            addTuple(computer);
        }

        releaseLocalDatabaseReference();

        // Monitor for network changes to invalidate our PC state
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            networkCallback = new ConnectivityManager.NetworkCallback() {
                // A network change (Tailscale or Wi-Fi switching) is not proof that a PC went away: keep each
                // PC's state, drop the "active address" so the next poll re-picks, and poll again at once.
                @Override
                public void onAvailable(Network network) {
                    LimeLog.info("Re-polling PCs for new available network");
                    repollAll();
                }

                @Override
                public void onLost(Network network) {
                    LimeLog.info("Network lost: re-polling PCs, offline only if they stop answering");
                    repollAll();
                }
            };

            ConnectivityManager connMgr = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            connMgr.registerDefaultNetworkCallback(networkCallback);
        }
    }

    @Override
    public void onDestroy() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            ConnectivityManager connMgr = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            connMgr.unregisterNetworkCallback(networkCallback);
        }

        // FIXME: Should await termination here but we have timeout issues in HttpURLConnection

        // Remove the initial DB reference
        releaseLocalDatabaseReference();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    public class ApplistPoller {
        private Thread thread;
        private final ComputerDetails computer;
        private final Object pollEvent = new Object();
        private boolean receivedAppList = false;

        public ApplistPoller(ComputerDetails computer) {
            this.computer = computer;
        }

        public void pollNow() {
            synchronized (pollEvent) {
                pollEvent.notify();
            }
        }

        private boolean waitPollingDelay() {
            try {
                synchronized (pollEvent) {
                    if (receivedAppList) {
                        // If we've already reported an app list successfully,
                        // wait the full polling period
                        pollEvent.wait(APPLIST_POLLING_PERIOD_MS);
                    }
                    else {
                        // If we've failed to get an app list so far, retry much earlier
                        pollEvent.wait(APPLIST_FAILED_POLLING_RETRY_MS);
                    }
                }
            } catch (InterruptedException e) {
                return false;
            }

            return thread != null && !thread.isInterrupted();
        }

        private PollingTuple getPollingTuple(ComputerDetails details) {
            synchronized (pollingTuples) {
                for (PollingTuple tuple : pollingTuples) {
                    if (details.uuid.equals(tuple.computer.uuid)) {
                        return tuple;
                    }
                }
            }

            return null;
        }

        public void start() {
            thread = new Thread() {
                @Override
                public void run() {
                    int emptyAppListResponses = 0;
                    do {
                        // Can't poll if it's not online or paired
                        if (computer.state != ComputerDetails.State.ONLINE ||
                                computer.pairState != PairingManager.PairState.PAIRED) {
                            if (listener != null) {
                                listener.notifyComputerUpdated(computer);
                            }
                            continue;
                        }

                        // Can't poll if there's no UUID yet
                        if (computer.uuid == null) {
                            continue;
                        }

                        PollingTuple tuple = getPollingTuple(computer);

                        try {
                            NvHTTP http = new NvHTTP(ServerHelper.getCurrentAddressFromComputer(computer), computer.httpsPort, idManager.getUniqueId(),
                                    computer.serverCert, PlatformBinding.getCryptoProvider(ComputerManagerService.this));

                            String appList;
                            if (tuple != null) {
                                // If we're polling this machine too, grab the network lock
                                // while doing the app list request to prevent other requests
                                // from being issued in the meantime.
                                synchronized (tuple.networkLock) {
                                    appList = http.getAppListRaw();
                                }
                            }
                            else {
                                // No polling is happening now, so we just call it directly
                                appList = http.getAppListRaw();
                            }

                            List<NvApp> list = NvHTTP.getAppListByReader(new StringReader(appList));
                            if (list.isEmpty()) {
                                LimeLog.warning("Empty app list received from "+computer.uuid);

                                // The app list might actually be empty, so if we get an empty response a few times
                                // in a row, we'll go ahead and believe it.
                                emptyAppListResponses++;
                            }
                            if (!appList.isEmpty() &&
                                    (!list.isEmpty() || emptyAppListResponses >= EMPTY_LIST_THRESHOLD)) {
                                // Open the cache file
                                try (final OutputStream cacheOut = CacheHelper.openCacheFileForOutput(
                                        getCacheDir(), "applist", computer.uuid)
                                ) {
                                    CacheHelper.writeStringToOutputStream(cacheOut, appList);
                                } catch (IOException e) {
                                    e.printStackTrace();
                                }

                                // Reset empty count if it wasn't empty this time
                                if (!list.isEmpty()) {
                                    emptyAppListResponses = 0;
                                }

                                // Update the computer
                                computer.rawAppList = appList;
                                receivedAppList = true;

                                // Notify that the app list has been updated
                                // and ensure that the thread is still active
                                if (listener != null && thread != null) {
                                    listener.notifyComputerUpdated(computer);
                                }
                            }
                            else if (appList.isEmpty()) {
                                LimeLog.warning("Null app list received from "+computer.uuid);
                            }
                        } catch (IOException e) {
                            e.printStackTrace();
                        } catch (XmlPullParserException e) {
                            e.printStackTrace();
                        }
                    } while (waitPollingDelay());
                }
            };
            thread.setName("App list polling thread for " + computer.name);
            thread.start();
        }

        public void stop() {
            if (thread != null) {
                thread.interrupt();

                // Don't join here because we might be blocked on network I/O

                thread = null;
            }
        }
    }
}

class PollingTuple {
    public Thread thread;
    public final ComputerDetails computer;
    public final Object networkLock;
    public long lastSuccessfulPollMs;

    public PollingTuple(ComputerDetails computer, Thread thread) {
        this.computer = computer;
        this.thread = thread;
        this.networkLock = new Object();
    }
}

class ReachabilityTuple {
    public final String reachableAddress;
    public final ComputerDetails computer;

    public ReachabilityTuple(ComputerDetails computer, String reachableAddress) {
        this.computer = computer;
        this.reachableAddress = reachableAddress;
    }
}