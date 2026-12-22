package online.selfieproxy.portal.identityprovider.dto;

/** Mirrors selfieproxy-identity-provider's own UserGroupResultDto: either the id of the group, or an error to show. */
public record UserGroupResultDto(String id, String error) {
}
