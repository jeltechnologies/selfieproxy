package online.selfieproxy.identityprovider.internalapi.dto;

/** users: how many Users are in it. Ignored in a request, as is id when adding or renaming. */
public record UserGroupDto(String id, String name, int users) {
}
