import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;

/** Run with java IntegrationTokensTest. No credentials, network or test framework. */
public final class IntegrationTokensTest {
    private static final IntegrationTokens.Permission READ = IntegrationTokens.Permission.DEVICE_READ;
    private static final IntegrationTokens.Permission PLAN = IntegrationTokens.Permission.HEMS_READ;
    private static final IntegrationTokens.Permission SCHEDULE =
            IntegrationTokens.Permission.HEMS_SCHEDULE_READ;
    private static final IntegrationTokens.Permission CHANGE =
            IntegrationTokens.Permission.HEMS_MEMBERSHIP_CHANGE;

    private static final class TestClock extends Clock {
        Instant now = Instant.EPOCH;
        public Instant instant() { return now; }
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
    }

    private static void check(boolean ok, String description) {
        if (!ok) {
            throw new AssertionError(description);
        }
    }

    public static void main(String[] args) {
        TestClock clock = new TestClock();
        Set<IntegrationTokens.Permission> current = EnumSet.of(READ, PLAN, CHANGE);
        IntegrationTokens service = new IntegrationTokens(clock,
                (owner, system, device, action) -> "owner".equals(owner) && current.contains(action),
                "energy-api");

        Set<String> first = Collections.singleton("a");
        Set<String> both = new HashSet<>(Arrays.asList("a", "b"));
        IntegrationTokens.Issued ha = service.issueAfterConsent("owner", "home", both,
                EnumSet.of(READ, PLAN, CHANGE));
        clock.now = clock.now.plusSeconds(10);
        Set<IntegrationTokens.Permission> scopes = EnumSet.of(READ);
        IntegrationTokens.Issued dashboard = service.issueAfterConsent("owner", "home", first, scopes);
        scopes.add(PLAN);
        both.add("c");

        check(!ha.id.equals(dashboard.id) && !ha.bearer.equals(dashboard.bearer), "independent grants");
        check(service.permits(ha.bearer, "energy-api", "home", "a", CHANGE), "first device");
        check(service.permits(dashboard.bearer, "energy-api", "home", "a", READ), "parallel reader");
        check(service.permits(ha.bearer, "energy-api", "home", "b", PLAN), "second device");
        check(!service.permits(ha.bearer, "energy-api", "home", "c", READ), "device snapshot");
        check(!service.permits(dashboard.bearer, "energy-api", "home", "a", PLAN), "scope snapshot");
        check(!service.permits(dashboard.bearer, "energy-api", "home", "a", CHANGE), "read only");
        check(!service.permits(dashboard.bearer, "energy-api", "home", "b", READ), "unselected device");
        check(!service.permits(ha.bearer, "energy-api", "other", "a", READ), "another system");
        check(!service.permits(ha.bearer, "app", "home", "a", READ), "wrong audience");
        check(!service.permits(null, "energy-api", "home", "a", READ), "missing token");
        check(!service.permits("invalid", "energy-api", "home", "a", READ), "unknown token");

        try {
            service.issueAfterConsent("owner", "home", first, EnumSet.of(CHANGE));
            throw new AssertionError("write without readback");
        } catch (IllegalArgumentException expected) {
            // No grant created.
        }
        try {
            service.issueAfterConsent("other", "home", first, EnumSet.of(READ));
            throw new AssertionError("unrelated account");
        } catch (SecurityException expected) {
            // No grant created.
        }
        current.add(SCHEDULE);
        Set<String> roster = new HashSet<>(Arrays.asList("a", "b"));
        IntegrationTokens.Issued viewer = service.issueAfterConsent("owner", "home", roster,
                EnumSet.of(SCHEDULE));
        check(service.permitsSchedule(viewer.bearer, "energy-api", "home", roster), "schedule");
        check(!service.permits(viewer.bearer, "energy-api", "home", "a", SCHEDULE), "single check");
        check(!service.permitsSchedule(ha.bearer, "energy-api", "home", roster), "separate consent");
        check(!service.permits(viewer.bearer, "energy-api", "home", "a", CHANGE), "no control");
        check(!service.permitsSchedule(viewer.bearer, "energy-api", "other", roster), "wrong home");
        check(!service.permitsSchedule(viewer.bearer, "energy-api", "home", null), "unknown roster");
        check(!service.permitsSchedule(viewer.bearer, "energy-api", "home",
                Collections.emptySet()), "empty roster");
        check(!service.permitsSchedule(viewer.bearer, "energy-api", "home", first), "device left");
        check(!service.permitsSchedule(viewer.bearer, "energy-api", "home", both), "device joined");
        current.remove(SCHEDULE);
        check(!service.permitsSchedule(viewer.bearer, "energy-api", "home", roster), "lost access");
        current.add(SCHEDULE);
        service.revoke("owner", viewer.id);
        check(!service.permitsSchedule(viewer.bearer, "energy-api", "home", roster), "lost grant");

        current.remove(PLAN);
        check(!service.permits(ha.bearer, "energy-api", "home", "a", CHANGE), "lost readback");
        current.clear();
        check(!service.permits(ha.bearer, "energy-api", "home", "a", READ), "access withdrawn");
        current.add(READ);

        service.revoke("other", ha.id);
        check(service.permits(ha.bearer, "energy-api", "home", "a", READ), "owner-only revocation");
        service.revoke("owner", ha.id);
        check(!service.permits(ha.bearer, "energy-api", "home", "a", READ), "revoked");
        check(service.permits(dashboard.bearer, "energy-api", "home", "a", READ), "reader survives");
        clock.now = dashboard.expiresAt.minusNanos(1);
        check(service.permits(dashboard.bearer, "energy-api", "home", "a", READ), "before expiry");
        clock.now = dashboard.expiresAt;
        check(!service.permits(dashboard.bearer, "energy-api", "home", "a", READ), "at expiry");
        System.out.println("Integration token checks passed");
    }
}
