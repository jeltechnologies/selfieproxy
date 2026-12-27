package online.selfieproxy.identityprovider.internalapi;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import online.selfieproxy.identityprovider.domain.IdpSessionService;
import online.selfieproxy.identityprovider.domain.Program;
import online.selfieproxy.identityprovider.domain.ProgramStore;
import online.selfieproxy.identityprovider.domain.ProgramStore.InvalidProgramException;
import online.selfieproxy.identityprovider.domain.ProgramType;
import online.selfieproxy.identityprovider.domain.UserGroup;
import online.selfieproxy.identityprovider.domain.UserGroupStore;
import online.selfieproxy.identityprovider.internalapi.dto.ApiErrorDto;
import online.selfieproxy.identityprovider.internalapi.dto.ProgramDto;
import online.selfieproxy.identityprovider.internalapi.dto.ProgramResultDto;

/** Backend for selfieproxy-portal's OIDC clients page and for configuration exports, see InternalUsersController. */
@RestController
public class InternalProgramsController {

	/** bcrypt uses no more than 72 bytes. */
	private static final Pattern SECRET = Pattern.compile("[!-~]{16,72}");
	private static final Pattern BCRYPT = Pattern.compile("\\$2[aby]?\\$\\d{2}\\$[./A-Za-z0-9]{53}");

	private final ProgramStore programStore;
	private final UserGroupStore userGroupStore;
	private final IdpSessionService idpSessionService;
	private final PasswordEncoder passwordEncoder;

	public InternalProgramsController(ProgramStore programStore, UserGroupStore userGroupStore, IdpSessionService idpSessionService,
			PasswordEncoder passwordEncoder) {
		this.programStore = programStore;
		this.userGroupStore = userGroupStore;
		this.idpSessionService = idpSessionService;
		this.passwordEncoder = passwordEncoder;
	}

	@GetMapping("/internal/programs")
	public List<ProgramDto> list() {
		return programStore.list().stream()
				.map(p -> new ProgramDto(p.id(), p.clientId(), p.type().name(), p.serviceLogin(), null, p.secretHash(),
						p.encryptedSecret(), p.redirectUris(), p.postLogoutUris(), p.groups(), p.loginPageId(), p.loginPageName()))
				.toList();
	}

	@PostMapping("/internal/programs")
	public ProgramResultDto add(@RequestBody ProgramDto request) {
		return result(() -> save(null, request, Optional.empty()));
	}

	@PutMapping("/internal/programs/{id}")
	public ResponseEntity<?> change(@PathVariable String id, @RequestBody ProgramDto request) {
		Optional<Program> current = programStore.find(id);
		if (current.isEmpty()) {
			return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ApiErrorDto("Unknown OIDC client."));
		}
		return ResponseEntity.ok(result(() -> save(id, request, current)));
	}

	@DeleteMapping("/internal/programs/{id}")
	public ResponseEntity<Void> remove(@PathVariable String id) {
		programStore.remove(id);
		idpSessionService.endProgram(id);
		return ResponseEntity.noContent().build();
	}

	/**
	 * From a configuration export, with its id and the hash of its secret, so that the program keeps working. One that already exists here, by id
	 * or client ID, is left as it is; the id returned is the one to use here.
	 */
	@PostMapping("/internal/programs-import")
	public ProgramResultDto importProgram(@RequestBody ProgramDto request) {
		Optional<Program> existing = programStore.list().stream()
				.filter(p -> p.id().equals(request.id()) || p.clientId().equalsIgnoreCase(request.clientId())).findFirst();
		if (existing.isPresent()) {
			return new ProgramResultDto(existing.get().id(), null);
		}
		return result(() -> {
			if (request.id() == null || !request.id().matches("[A-Za-z0-9-]{1,64}")) {
				throw new InvalidProgramException("Invalid OIDC client.");
			}
			if (request.secretHash() != null && !BCRYPT.matcher(request.secretHash()).matches()) {
				throw new InvalidProgramException("The client secret in the configuration export is not in a supported format.");
			}
			return programStore.save(program(request.id(), request, request.secretHash(), request.encryptedSecret()));
		});
	}

	private Program save(String id, ProgramDto request, Optional<Program> current) {
		String secretHash = current.map(Program::secretHash).orElse(null);
		String encryptedSecret = current.map(Program::encryptedSecret).orElse(null);
		if (request.secret() != null && !request.secret().isEmpty()) {
			if (!SECRET.matcher(request.secret()).matches()) {
				throw new InvalidProgramException("The client secret must have 16 to 72 characters, without spaces or accents.");
			}
			secretHash = passwordEncoder.encode(request.secret());
			encryptedSecret = request.encryptedSecret();
		}
		return programStore.save(program(id, request, secretHash, encryptedSecret));
	}

	private Program program(String id, ProgramDto request, String secretHash, String encryptedSecret) {
		List<String> groups = userGroupStore.list().stream().map(UserGroup::id).toList();
		ProgramType type;
		try {
			type = request.type() == null ? null : ProgramType.valueOf(request.type());
		} catch (IllegalArgumentException e) {
			type = null;
		}
		return new Program(id, request.clientId(), type, request.serviceLogin(), secretHash, encryptedSecret,
				request.redirectUris(), request.postLogoutUris(),
				orEmpty(request.groups()).stream().filter(groups::contains).toList(), request.loginPageId(), request.loginPageName());
	}

	private static List<String> orEmpty(List<String> list) {
		return list == null ? List.of() : list;
	}

	private static ProgramResultDto result(Supplier<Program> change) {
		try {
			return new ProgramResultDto(change.get().id(), null);
		} catch (InvalidProgramException e) {
			return new ProgramResultDto(null, e.getMessage());
		}
	}
}
