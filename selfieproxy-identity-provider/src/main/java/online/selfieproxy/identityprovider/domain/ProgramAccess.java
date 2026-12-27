package online.selfieproxy.identityprovider.domain;

import org.springframework.stereotype.Component;

/** Who may log in to which OIDC client: the same rule boringproxy applies to servers, one shared group is enough and the admin always may. */
@Component
public class ProgramAccess {

	private final UserStore userStore;
	private final UserGroupStore userGroupStore;

	public ProgramAccess(UserStore userStore, UserGroupStore userGroupStore) {
		this.userStore = userStore;
		this.userGroupStore = userGroupStore;
	}

	public boolean mayUse(Login login, Program program) {
		if (!program.type().hasUsers()) {
			return false;
		}
		if (login.admin()) {
			return true;
		}
		return userStore.find(login.username()).filter(user -> !user.disabled())
				.filter(user -> userGroupStore.list().stream().map(UserGroup::id)
						.anyMatch(group -> user.groups().contains(group) && program.groups().contains(group)))
				.isPresent();
	}
}
