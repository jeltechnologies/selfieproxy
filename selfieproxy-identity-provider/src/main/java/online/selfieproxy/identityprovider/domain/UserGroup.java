package online.selfieproxy.identityprovider.domain;

/**
 * Decides, per exposed server, which Users get in. Users and servers refer to the id, which is random
 * and never changes: a rename changes nothing else, and a removed group can't give access again when a
 * new one gets its name.
 *
 * The admin's own group, ADMINISTRATORS, is not stored: it always exists, has exactly one member and
 * can't be changed.
 */
public record UserGroup(String id, String name) {

	public static final String ADMINISTRATORS = "Administrators";
}
