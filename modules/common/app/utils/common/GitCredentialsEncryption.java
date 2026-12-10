package utils.common;

import javax.inject.Singleton;

@Singleton
public class GitCredentialsEncryption extends CredentialsEncryption {

    public GitCredentialsEncryption() {
        super("jatos-git-credentials-v1", "Git");
    }
}
