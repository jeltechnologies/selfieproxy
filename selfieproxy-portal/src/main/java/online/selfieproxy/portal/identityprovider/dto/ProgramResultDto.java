package online.selfieproxy.portal.identityprovider.dto;

/** Either the id of the program, or an error to show to the admin. */
public record ProgramResultDto(String id, String error) {
}
