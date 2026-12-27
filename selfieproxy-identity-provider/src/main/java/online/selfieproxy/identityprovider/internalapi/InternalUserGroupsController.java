package online.selfieproxy.identityprovider.internalapi;

import java.util.List;
import java.util.function.Supplier;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import online.selfieproxy.identityprovider.domain.ProgramStore;
import online.selfieproxy.identityprovider.domain.User;
import online.selfieproxy.identityprovider.domain.UserGroupStore;
import online.selfieproxy.identityprovider.domain.UserGroupStore.InvalidNameException;
import online.selfieproxy.identityprovider.domain.UserStore;
import online.selfieproxy.identityprovider.internalapi.dto.ApiErrorDto;
import online.selfieproxy.identityprovider.internalapi.dto.UserGroupDto;
import online.selfieproxy.identityprovider.internalapi.dto.UserGroupResultDto;

/**
 * Backend for selfieproxy-portal's User groups page, see InternalUsersController. The built-in
 * Administrators group isn't in here, so there is no way to change it.
 */
@RestController
public class InternalUserGroupsController {

	private final UserGroupStore userGroupStore;
	private final UserStore userStore;
	private final ProgramStore programStore;

	public InternalUserGroupsController(UserGroupStore userGroupStore, UserStore userStore, ProgramStore programStore) {
		this.userGroupStore = userGroupStore;
		this.userStore = userStore;
		this.programStore = programStore;
	}

	@GetMapping("/internal/user-groups")
	public List<UserGroupDto> list() {
		List<User> users = userStore.list();
		return userGroupStore.list().stream()
				.map(g -> new UserGroupDto(g.id(), g.name(), (int) users.stream().filter(u -> u.groups().contains(g.id())).count()))
				.toList();
	}

	@PostMapping("/internal/user-groups")
	public UserGroupResultDto add(@RequestBody UserGroupDto request) {
		return result(() -> userGroupStore.add(request.name()).id());
	}

	@PutMapping("/internal/user-groups/{id}")
	public ResponseEntity<?> rename(@PathVariable String id, @RequestBody UserGroupDto request) {
		UserGroupResultDto result = result(() -> userGroupStore.rename(id, request.name()) ? id : null);
		if (result.id() == null && result.error() == null) {
			return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ApiErrorDto("Unknown user group."));
		}
		return ResponseEntity.ok(result);
	}

	/** The usernames of all its members. Returns the ones who were added or taken out. The admin and unknown names are ignored. */
	@PutMapping("/internal/user-groups/{id}/members")
	public ResponseEntity<?> setMembers(@PathVariable String id, @RequestBody List<String> usernames) {
		if (userGroupStore.list().stream().noneMatch(g -> g.id().equals(id))) {
			return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ApiErrorDto("Unknown user group."));
		}
		return ResponseEntity.ok(userStore.setGroupMembers(id, usernames));
	}

	@DeleteMapping("/internal/user-groups/{id}")
	public ResponseEntity<Void> remove(@PathVariable String id) {
		userGroupStore.remove(id);
		userStore.removeGroup(id);
		programStore.removeGroup(id);
		return ResponseEntity.noContent().build();
	}

	/** For a configuration import. The id returned is the one to use here, see UserGroupStore.findOrAdd. */
	@PostMapping("/internal/user-groups-import")
	public UserGroupResultDto importGroup(@RequestBody UserGroupDto request) {
		return result(() -> userGroupStore.findOrAdd(request.id(), request.name()).id());
	}

	private static UserGroupResultDto result(Supplier<String> change) {
		try {
			return new UserGroupResultDto(change.get(), null);
		} catch (InvalidNameException e) {
			return new UserGroupResultDto(null, e.getMessage());
		}
	}
}
