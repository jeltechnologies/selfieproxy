package online.selfieproxy.identityprovider.internalapi.dto;

/** Always 200, like UserResultDto: either the id of the group, or an error to show to the admin. */
public record UserGroupResultDto(String id, String error) {
}
