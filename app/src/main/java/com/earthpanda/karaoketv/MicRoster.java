package com.earthpanda.karaoketv;

import java.util.HashSet;
import java.util.Set;

/** Owned by the session worker. Immutable entries can be handed to the UI. */
final class MicRoster {
    static final int CAPACITY = 4;

    enum State {
        JOINING("连接中"), READY("已连接"), LIVE("开麦"), MUTED("静音"),
        RECONNECTING("重连中"), LEFT("已断开"), REMOVED("已移除");

        final String label;
        State(String label) { this.label = label; }
    }

    static final class Seat {
        final int number;
        final String client, name;
        final State state;

        Seat(int number, String client, String name, State state) {
            this.number = number;
            this.client = client;
            this.name = name;
            this.state = state;
        }

        boolean occupied() { return state != State.LEFT && state != State.REMOVED; }
        boolean connected() { return state == State.READY || state == State.LIVE || state == State.MUTED; }
    }

    private final Seat[] seats = new Seat[CAPACITY];
    private final Set<String> removed = new HashSet<>();

    boolean blocked(String client) { return removed.contains(client); }
    Seat[] snapshot() { return seats.clone(); }

    Seat find(String client) {
        for (Seat seat : seats) if (seat != null && seat.client.equals(client)) return seat;
        return null;
    }

    Seat join(String client, boolean reconnect) {
        if (blocked(client)) return null;
        Seat prior = find(client);
        if (prior != null && prior.occupied() && !reconnect) return null;
        int index = prior == null ? 0 : prior.number - 1;
        if (prior == null) {
            while (index < seats.length && seats[index] != null && seats[index].occupied()) index++;
            if (index == seats.length) return null;
        }
        return seats[index] = new Seat(index + 1, client, prior == null ? "手机" : prior.name,
                reconnect ? State.RECONNECTING : State.JOINING);
    }

    void update(String client, State state) {
        Seat old = find(client);
        if (old == null || !old.occupied() || old.state == state) return;
        seats[old.number - 1] = new Seat(old.number, client, old.name, state);
    }

    void identify(String client, String model) {
        Seat old = find(client);
        if (old == null || !old.occupied() || model.length() > 64) return;
        String name = model.trim().replaceAll(" +", " ");
        if (!name.matches("[\\p{L}\\p{N} ._()+-]{1,32}") || name.equals(old.name)) return;
        seats[old.number - 1] = new Seat(old.number, client, name, old.state);
    }

    Seat leave(String client, boolean kick) {
        Seat old = find(client);
        if (old == null || !old.occupied()) return null;
        if (kick) removed.add(client);
        return seats[old.number - 1] = new Seat(old.number, client, old.name, kick ? State.REMOVED : State.LEFT);
    }

    void clearNotice(Seat notice) {
        if (!notice.occupied() && seats[notice.number - 1] == notice) seats[notice.number - 1] = null;
    }
}
