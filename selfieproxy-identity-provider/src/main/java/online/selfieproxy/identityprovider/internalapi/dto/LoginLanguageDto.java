package online.selfieproxy.identityprovider.internalapi.dto;

import java.util.List;

public record LoginLanguageDto(String name, List<String> locales) {
}
