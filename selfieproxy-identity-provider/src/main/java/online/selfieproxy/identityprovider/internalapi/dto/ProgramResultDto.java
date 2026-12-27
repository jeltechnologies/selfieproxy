package online.selfieproxy.identityprovider.internalapi.dto;

/** Always 200, like UserResultDto: either the id of the program, or an error to show to the admin. */
public record ProgramResultDto(String id, String error) {
}
