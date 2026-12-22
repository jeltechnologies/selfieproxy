package online.selfieproxy.identityprovider.domain;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import online.selfieproxy.identityprovider.config.AdminAuthProperties;

class AdminUserStoreTest {

	@Test
	void anAdminWithoutAPasswordIsNeverCreated(@TempDir Path dir) {
		Path file = dir.resolve("admin-user.json");
		AdminUserStore store = new AdminUserStore(file.toString(), new AdminAuthProperties("admin", " "), new BCryptPasswordEncoder());
		assertThrows(IllegalStateException.class, store::bootstrapIfAbsent);
		assertFalse(Files.exists(file));
	}
}
