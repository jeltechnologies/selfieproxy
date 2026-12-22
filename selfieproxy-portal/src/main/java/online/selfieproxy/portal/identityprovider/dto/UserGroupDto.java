package online.selfieproxy.portal.identityprovider.dto;

/** Mirrors selfieproxy-identity-provider's own UserGroupDto. users: how many Users are in it, ignored in a request. */
public record UserGroupDto(String id, String name, int users) {
}
