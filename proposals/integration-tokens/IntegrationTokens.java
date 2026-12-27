import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Proposed provider-side policy. In-memory, one instance per API audience. */
final class IntegrationTokens {
    enum Permission { DEVICE_READ, HEMS_READ, HEMS_SCHEDULE_READ, HEMS_MEMBERSHIP_CHANGE }

    /** Consult current account and resource permissions, even after consent. */
    interface Access {
        boolean allowed(String owner, String system, String device, Permission action);
    }

    /** Return once to the approved installation. Never log the bearer. */
    static final class Issued {
        final UUID id;
        final String bearer;
        final Instant expiresAt;

        private Issued(UUID id, String bearer, Instant expiresAt) {
            this.id = id;
            this.bearer = bearer;
            this.expiresAt = expiresAt;
        }
    }

    private static final class Grant {
        final UUID id = UUID.randomUUID();
        final String owner;
        final String system;
        final Set<String> devices;
        final Set<Permission> permissions;
        final Instant expiresAt;

        Grant(String owner, String system, Set<String> devices, Set<Permission> permissions,
              Instant expiresAt) {
            this.owner = required(owner);
            this.system = required(system);
            this.devices = new HashSet<>(devices);
            this.permissions = new HashSet<>(permissions);
            this.expiresAt = expiresAt;
            this.devices.forEach(IntegrationTokens::required);
            if (this.devices.isEmpty() || this.permissions.isEmpty() || this.permissions.contains(null)) {
                throw new IllegalArgumentException("Select devices and permissions");
            }
            if (this.permissions.contains(Permission.HEMS_MEMBERSHIP_CHANGE)
                    && !this.permissions.contains(Permission.HEMS_READ)) {
                throw new IllegalArgumentException("Membership changes require readback");
            }
        }
    }

    private final Clock clock;
    private final Access access;
    private final String audience;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Grant> grants = new HashMap<>();

    IntegrationTokens(Clock clock, Access access, String audience) {
        this.clock = Objects.requireNonNull(clock);
        this.access = Objects.requireNonNull(access);
        this.audience = required(audience);
    }

    // Internal call from the provider's authenticated consent flow only.
    synchronized Issued issueAfterConsent(String owner, String system, Set<String> devices,
                                          Set<Permission> permissions) {
        Instant now = clock.instant();
        Grant grant = new Grant(owner, system, devices, permissions, now.plus(Duration.ofHours(1)));
        for (String device : grant.devices) {
            for (Permission permission : grant.permissions) {
                if (!access.allowed(owner, system, device, permission)) {
                    throw new SecurityException("Permission unavailable");
                }
            }
        }
        grants.values().removeIf(g -> !now.isBefore(g.expiresAt));
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String bearer = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        grants.put(digest(bearer), grant);
        return new Issued(grant.id, bearer, grant.expiresAt);
    }

    // The resource server selects the audience, target and required action.
    synchronized boolean permits(String bearer, String targetApi, String system, String device,
                                 Permission action) {
        return action != Permission.HEMS_SCHEDULE_READ
                && permitsDevice(bearer, targetApi, system, device, action);
    }

    private boolean permitsDevice(String bearer, String targetApi, String system, String device,
                                  Permission action) {
        if (!audience.equals(targetApi) || bearer == null || bearer.length() != 43) {
            return false;
        }
        Grant grant = grants.get(digest(bearer));
        return grant != null && clock.instant().isBefore(grant.expiresAt)
                && grant.system.equals(system) && grant.devices.contains(device)
                && grant.permissions.contains(action)
                && access.allowed(grant.owner, system, device, action)
                && (action != Permission.HEMS_MEMBERSHIP_CHANGE
                    || access.allowed(grant.owner, system, device, Permission.HEMS_READ));
    }

    // An AI schedule can reveal activity across the entire home. The provider
    // supplies the complete current roster from the same snapshot as the
    // schedule. A single device check cannot authorise this response.
    synchronized boolean permitsSchedule(String bearer, String targetApi, String system,
                                         Set<String> currentRoster) {
        if (currentRoster == null || currentRoster.isEmpty()) {
            return false;
        }
        for (String device : currentRoster) {
            if (!permitsDevice(bearer, targetApi, system, device, Permission.HEMS_SCHEDULE_READ)) {
                return false;
            }
        }
        // Require new consent if the membership has changed in either direction.
        Grant grant = grants.get(digest(bearer));
        return grant != null && clock.instant().isBefore(grant.expiresAt)
                && grant.devices.equals(currentRoster);
    }

    // The app can revoke one installation by public ID without retrieving its token.
    synchronized void revoke(String authenticatedOwner, UUID id) {
        grants.values().removeIf(g -> g.owner.equals(authenticatedOwner) && g.id.equals(id));
    }

    private static String required(String value) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Missing identifier");
        }
        return value;
    }

    private static String digest(String bearer) {
        try {
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            return Base64.getEncoder().encodeToString(sha256.digest(bearer.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
