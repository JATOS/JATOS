package utils.common;

import javax.inject.Singleton;

@Singleton
public class AiCredentialsEncryption extends CredentialsEncryption {

    public AiCredentialsEncryption() {
        super("jatos-ai-credentials-v1", "AI");
    }
}
