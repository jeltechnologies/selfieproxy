package online.selfieproxy.identityprovider.domain;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import online.selfieproxy.identityprovider.config.AdminAuthProperties;

/**
 * Self-provisions Selfie Proxy's persisted admin-password record, mirroring
 * SigningKeyProvider's check-disk/generate-if-absent/persist shape: on first
 * boot, if no record file exists yet, bcrypt-hashes
 * admin-portal.bootstrap-password into a new record with
 * mustChangePassword=true. Every subsequent login/change goes through this
 * file, so ADMIN_PORTAL_BOOTSTRAP_PASSWORD in .env is only ever consulted
 * once. A read/parse failure of an *existing* record file is treated as real
 * corruption and is fatal, same posture as SigningKeyProvider.
 *
 * A blank bootstrap password is fatal too: it would seed a live admin account
 * that anyone can log in to.
 *
 * load() also migrates records persisted before the username field existed:
 * such a file deserializes with username()==null (Jackson leaves missing
 * record components null rather than failing), which would otherwise both
 * blank out the Users page's admin-row username field and permanently break
 * LoginController's username check ("admin".equals(null) is always false).
 * Backfilled from admin-portal.username and persisted immediately so this
 * only happens once.
 */
@Component
public class AdminUserStore {

	private static final Logger log = LoggerFactory.getLogger(AdminUserStore.class);

	private final Path path;
	private final AdminAuthProperties authProperties;
	private final PasswordEncoder passwordEncoder;
	private final ObjectMapper objectMapper = JsonMapper.builder().enable(SerializationFeature.INDENT_OUTPUT).build();
	private final Object lock = new Object();

	public AdminUserStore(@Value("${admin-portal.user-store-path}") String path, AdminAuthProperties authProperties,
			PasswordEncoder passwordEncoder) {
		this.path = Path.of(path);
		this.authProperties = authProperties;
		this.passwordEncoder = passwordEncoder;
	}

	@EventListener(ApplicationReadyEvent.class)
	public void bootstrapIfAbsent() {
		if (Files.exists(path)) {
			return;
		}
		if (authProperties.bootstrapPassword() == null || authProperties.bootstrapPassword().isBlank()) {
			throw new IllegalStateException("ADMIN_PORTAL_BOOTSTRAP_PASSWORD is not set, it is needed to create the admin account");
		}
		try {
			Files.createDirectories(path.getParent());
		} catch (IOException e) {
			throw new IllegalStateException("Failed to create parent directory for " + path, e);
		}
		save(new AdminUser(authProperties.username(), passwordEncoder.encode(authProperties.bootstrapPassword()), true));
		log.info("Bootstrapped admin password record at {}", path);
	}

	public AdminUser load() {
		synchronized (lock) {
			AdminUser user;
			try {
				user = objectMapper.readValue(path.toFile(), AdminUser.class);
			} catch (Exception e) {
				throw new IllegalStateException("Failed to read " + path, e);
			}
			if (user.username() == null || user.username().isBlank()) {
				user = user.withLogin(authProperties.username(), user.passwordHash());
				save(user);
				log.info("Migrated admin record at {} to include a username (backfilled from admin-portal.username)", path);
			}
			if (user.id() == null) {
				user = user.withId(UUID.randomUUID().toString());
				save(user);
			}
			return user;
		}
	}

	public void recordLogin(Instant at) {
		synchronized (lock) {
			save(load().withLastLoginAt(at));
		}
	}

	public void save(AdminUser user) {
		synchronized (lock) {
			if (user.id() == null) {
				user = user.withId(Files.exists(path) ? load().id() : UUID.randomUUID().toString());
			}
			try {
				objectMapper.writeValue(path.toFile(), user);
			} catch (Exception e) {
				throw new IllegalStateException("Failed to write " + path, e);
			}
		}
	}
}
