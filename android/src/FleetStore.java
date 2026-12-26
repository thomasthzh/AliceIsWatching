package studio.prism.deck;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

// Multi-machine fleet & session store keyed strictly by (machineId, agent, sessionId) (P0-03).
// Guarantees zero cross-machine session bleed even when two machines have identical sessionIds.
// Offline status on one machine NEVER auto-switches the user's selected machine filter.
public final class FleetStore {
    public static final class SessionKey {
        public final String machineId;
        public final String agent;
        public final String sessionId;

        public SessionKey(String machineId, String agent, String sessionId) {
            this.machineId = machineId == null ? "" : machineId;
            this.agent = Presence.AgentKind.from(agent).wire;
            this.sessionId = sessionId == null ? "" : sessionId;
        }

        public String wireKey() {
            return machineId + "|" + agent + "|" + sessionId;
        }

        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof SessionKey)) return false;
            SessionKey other = (SessionKey) o;
            return machineId.equals(other.machineId)
                    && agent.equals(other.agent)
                    && sessionId.equals(other.sessionId);
        }

        @Override public int hashCode() {
            int h = machineId.hashCode();
            h = 31 * h + agent.hashCode();
            h = 31 * h + sessionId.hashCode();
            return h;
        }
    }

    public static final class MachineRuntime {
        public final String machineId;
        public String alias;
        public String os;
        public String url;
        public String tailscaleHost;
        public Presence.TransportState transportState = Presence.TransportState.DISCOVERED;
        public String vaultStatus = MachineVault.STATUS_ACTIVE;
        public long rttMs = -1;
        public int pendingApprovals = 0;
        public final Map<String, Presence.AgentControlState> agentStates = new HashMap<>();
        public final Map<String, List<String>> agentCaps = new HashMap<>();

        public MachineRuntime(String machineId, String alias, String os, String url) {
            this.machineId = machineId;
            this.alias = alias;
            this.os = os;
            this.url = url;
            this.tailscaleHost = extractHost(url);
        }

        public boolean hasCapability(String agent, String cap) {
            Presence.AgentKind kind = Presence.AgentKind.from(agent);
            if (kind.forcedReadOnly) return "read".equals(cap);
            List<String> caps = agentCaps.get(kind.wire);
            return caps != null && caps.contains(cap);
        }

        private static String extractHost(String u) {
            if (u == null) return "";
            String s = u.replace("https://", "").replace("http://", "");
            int slash = s.indexOf('/');
            return slash >= 0 ? s.substring(0, slash) : s;
        }
    }

    public static final class SessionEntry {
        public final SessionKey key;
        public final String title;
        public final String cwd;
        public final Presence.AgentControlState agentState;
        public final List<String> capabilities;
        public final int unreadCount;
        public final int pendingApprovals;
        public final boolean hasTaskBadge;
        public final String hookState;
        public final long updatedAtMs;
        public final String lastPreview;

        public SessionEntry(SessionKey key, String title, String cwd, Presence.AgentControlState agentState,
                            List<String> capabilities, int unreadCount, int pendingApprovals,
                            boolean hasTaskBadge, String hookState, long updatedAtMs, String lastPreview) {
            this.key = key;
            this.title = title == null ? "" : title;
            this.cwd = cwd == null ? "" : cwd;
            this.agentState = agentState == null ? Presence.AgentControlState.HISTORY_ONLY : agentState;
            this.capabilities = capabilities == null
                    ? Collections.singletonList("read")
                    : Collections.unmodifiableList(new ArrayList<>(capabilities));
            this.unreadCount = unreadCount;
            this.pendingApprovals = pendingApprovals;
            this.hasTaskBadge = hasTaskBadge;
            this.hookState = hookState == null ? "none" : hookState;
            this.updatedAtMs = updatedAtMs;
            this.lastPreview = lastPreview == null ? "" : lastPreview;
        }

        public boolean canWrite() {
            return !Presence.AgentKind.from(key.agent).forcedReadOnly
                    && (capabilities.contains("send") || capabilities.contains("steer") || capabilities.contains("queue"));
        }
    }

    private final Map<String, MachineRuntime> machines = new LinkedHashMap<>();
    private final Map<SessionKey, SessionEntry> sessions = new LinkedHashMap<>();
    private String selectedMachineFilter = ""; // "" = All machines (never auto-switched on offline!)

    public synchronized void upsertMachine(MachineRuntime m) {
        machines.put(m.machineId, m);
    }

    public synchronized void removeMachine(String machineId) {
        machines.remove(machineId);
        List<SessionKey> drop = new ArrayList<>();
        for (SessionKey k : sessions.keySet()) {
            if (k.machineId.equals(machineId)) drop.add(k);
        }
        for (SessionKey k : drop) sessions.remove(k);
        if (selectedMachineFilter.equals(machineId)) selectedMachineFilter = "";
    }

    public synchronized void setMachineTransport(String machineId, Presence.TransportState state, long rttMs) {
        MachineRuntime m = machines.get(machineId);
        if (m == null) return;
        m.transportState = state;
        if (rttMs >= 0) m.rttMs = rttMs;
        // Explicitly do NOT alter selectedMachineFilter when a machine goes offline!
    }

    public synchronized void setMachineRevoked(String machineId) {
        MachineRuntime m = machines.get(machineId);
        if (m == null) return;
        m.vaultStatus = MachineVault.STATUS_REVOKED;
        m.transportState = Presence.TransportState.OFFLINE;
    }

    // Lease decoupling (P0-05): immediately revoke write/approve capabilities for an agent when bridge drops.
    public synchronized void updateAgentCapabilities(String machineId, String agent,
                                                     Presence.AgentControlState state, List<String> caps) {
        MachineRuntime m = machines.get(machineId);
        if (m == null) return;
        Presence.AgentKind kind = Presence.AgentKind.from(agent);
        m.agentStates.put(kind.wire, kind.forcedReadOnly ? Presence.AgentControlState.HISTORY_ONLY : state);
        List<String> effective = kind.forcedReadOnly
                ? Collections.singletonList("read")
                : (caps == null ? Collections.singletonList("read") : new ArrayList<>(caps));
        m.agentCaps.put(kind.wire, Collections.unmodifiableList(effective));
    }

    public synchronized void replaceSessionsForMachine(String machineId, List<SessionEntry> list) {
        List<SessionKey> drop = new ArrayList<>();
        for (SessionKey k : sessions.keySet()) {
            if (k.machineId.equals(machineId)) drop.add(k);
        }
        for (SessionKey k : drop) sessions.remove(k);
        if (list != null) {
            for (SessionEntry s : list) {
                if (machineId.equals(s.key.machineId)) {
                    sessions.put(s.key, s);
                }
            }
        }
    }

    public synchronized void upsertSession(SessionEntry entry) {
        if (entry != null) sessions.put(entry.key, entry);
    }

    public synchronized SessionEntry getSession(SessionKey key) {
        return sessions.get(key);
    }

    public synchronized void setSelectedMachineFilter(String machineId) {
        this.selectedMachineFilter = machineId == null ? "" : machineId;
    }

    public synchronized String selectedMachineFilter() {
        return selectedMachineFilter;
    }

    public synchronized List<MachineRuntime> listMachines() {
        return new ArrayList<>(machines.values());
    }

    public synchronized MachineRuntime getMachine(String machineId) {
        return machines.get(machineId);
    }

    public synchronized Collection<String> allFingerprints() {
        return new ArrayList<>(machines.keySet());
    }

    public synchronized List<SessionEntry> filteredSessions(String agentFilterWire, String searchNeedle) {
        List<SessionEntry> out = new ArrayList<>();
        String q = searchNeedle == null ? "" : searchNeedle.trim().toLowerCase(java.util.Locale.ROOT);
        for (SessionEntry s : sessions.values()) {
            if (!selectedMachineFilter.isEmpty() && !selectedMachineFilter.equals(s.key.machineId)) continue;
            if (agentFilterWire != null && !agentFilterWire.isEmpty() && !agentFilterWire.equals(s.key.agent)) continue;
            if (!q.isEmpty()) {
                MachineRuntime m = machines.get(s.key.machineId);
                String hay = (s.title + " " + s.cwd + " " + s.lastPreview + " " + s.key.agent + " "
                        + (m == null ? "" : m.alias)).toLowerCase(java.util.Locale.ROOT);
                if (!hay.contains(q)) continue;
            }
            out.add(s);
        }
        Collections.sort(out, (a, b) -> {
            int c = Long.compare(b.updatedAtMs, a.updatedAtMs);
            if (c != 0) return c;
            c = a.key.machineId.compareTo(b.key.machineId);
            return c != 0 ? c : a.key.sessionId.compareTo(b.key.sessionId);
        });
        return out;
    }
}
