package cn.net.rms.abridgemap.mc.net;

import cn.net.rms.abridgemap.core.model.WorldIdentity;
import cn.net.rms.abridgemap.core.predict.FlatBaseline;
import cn.net.rms.abridgemap.core.predict.QuadrantLayout;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Server-policy gate for the map features. AutoBridge Special removed the companion module and
 * its networking entirely, so no handshake ever runs: the session stays in {@link State#NONE}
 * for the whole process, which is exactly the historical "no companion server" behaviour - every
 * feature gate answers "allowed", no seed or flat baseline is advertised, and a multiplayer world
 * identity falls back to its plain address.
 *
 * <p>The type is kept because the retained map services take it as their policy seam, and the
 * default answers are the same ones an absent companion always produced.</p>
 */
public final class CompanionSession {
    public enum State { NONE, HELLO_SENT, ACTIVE, NO_COMPANION, FAILED }

    private volatile State state = State.NONE;

    /** Called once per client tick by the session tracker; nothing to pump without a handshake. */
    public void tick() {
    }

    /** Called on disconnect: forget everything (there is nothing to forget). */
    public void reset() {
        state = State.NONE;
    }

    public State state() {
        return state;
    }

    public boolean isActive() {
        return state == State.ACTIVE;
    }

    /** Without a companion every remote world uses its plain address namespace. */
    public Optional<WorldIdentity> resolveWorldIdentity(final String address) {
        return Optional.of(WorldIdentity.multiplayer(address));
    }

    /** No companion ever advertises a world id or instance id. */
    public String companionWorldId() {
        return null;
    }

    public String companionInstanceId() {
        return null;
    }

    /** No companion means no advertised seed: prediction relies on the local/manual seed path. */
    public OptionalLong seedFor(final int dimIndex) {
        return OptionalLong.empty();
    }

    /** No companion policy can forbid anything; every gate keeps its historical allowed value. */
    public boolean entityRadarAllowed() {
        return true;
    }

    public boolean biomeMapAllowed() {
        return true;
    }

    public boolean structureSearchAllowed() {
        return true;
    }

    public boolean minimapAllowed() {
        return true;
    }

    public boolean worldMapAllowed() {
        return true;
    }

    public boolean waypointsAllowed() {
        return true;
    }

    public boolean predictionAllowed() {
        return true;
    }

    public String restrictionMessage() {
        return "";
    }

    /** Effective server chunk-send radius; -1 when no server advertised one. */
    public int serverViewDistance() {
        return -1;
    }

    public Optional<FlatBaseline> flatBaselineFor(final int dimIndex) {
        return Optional.empty();
    }

    public Optional<QuadrantLayout> quadraLayoutFor(final int dimIndex) {
        return Optional.empty();
    }
}
