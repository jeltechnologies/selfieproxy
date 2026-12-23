package online.selfieproxy.portal.identityprovider.dto;

import java.util.List;

/** A language that is part of Selfie Proxy, by English name, and the locales it is used for. */
public record LoginLanguageDto(String name, List<String> locales) {
}
