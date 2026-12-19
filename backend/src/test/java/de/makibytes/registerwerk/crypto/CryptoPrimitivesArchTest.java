package de.makibytes.registerwerk.crypto;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaCall;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.properties.HasName;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.library.freeze.FreezingArchRule;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.KeyGenerator;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.SecretKeySpec;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/**
 * Cryptographic primitives are created in the {@code crypto} module and nowhere else, so that an algorithm is chosen by
 * policy in one place. The rule is frozen: the call sites that exist today are listed in
 * {@code src/test/resources/archunit_store} and move onto the module phase by phase; a new one fails the build, and
 * the list can only get shorter.
 */
@DisplayName("Crypto primitives are created in the crypto module only")
class CryptoPrimitivesArchTest {

    private static JavaClasses classes;

    @BeforeAll
    static void importMainClasses() {
        classes = new ClassFileImporter()
                .withImportOption(new ImportOption.DoNotIncludeTests())
                .importPackages("de.makibytes.registerwerk");
    }

    @Test
    @DisplayName("no getInstance / SecretKeySpec outside de.makibytes.registerwerk.crypto")
    void noPrimitivesOutsideTheCryptoModule() {
        DescribedPredicate<JavaCall<?>> factoryCall = JavaCall.Predicates.target(HasName.Predicates.name("getInstance"))
                .and(JavaAccess.Predicates.targetOwner(JavaClass.Predicates.belongToAnyOf(
                        MessageDigest.class, Signature.class, Mac.class, Cipher.class, KeyPairGenerator.class,
                        KeyFactory.class, KeyGenerator.class, SecretKeyFactory.class, KeyAgreement.class)));
        DescribedPredicate<JavaAccess<?>> keySpec =
                JavaAccess.Predicates.targetOwner(JavaClass.Predicates.belongToAnyOf(SecretKeySpec.class));

        ArchRule rule = noClasses().that().resideOutsideOfPackage("de.makibytes.registerwerk.crypto..")
                .should().callMethodWhere(factoryCall)
                .orShould().callConstructorWhere(keySpec)
                .as("Cryptographic primitives (MessageDigest, Signature, Mac, Cipher, KeyPairGenerator, KeyFactory, "
                        + "KeyGenerator, SecretKeyFactory, KeyAgreement .getInstance and SecretKeySpec) are created "
                        + "only in the crypto module")
                .because("the algorithm must come from the crypto policy, never from a literal at the call site");

        FreezingArchRule.freeze(rule).check(classes);
    }
}
