package online.selfieproxy.portal.domain;

/** A user group as carried in a configuration export. BackupUser.groups and WebConfig.groups refer to the id. See BackupManifest.userGroups. */
public record BackupUserGroup(String id, String name) {
}
