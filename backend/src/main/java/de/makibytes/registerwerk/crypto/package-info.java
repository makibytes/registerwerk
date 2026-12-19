/**
 * The one place where cryptographic algorithms are chosen. Other modules ask for a <em>purpose</em> (audit row,
 * session token, secret at rest, ...) and get the algorithm the operator's policy names for it; every signature,
 * digest and ciphertext this module produces names its algorithm, so a policy change never strands old data.
 */
@org.springframework.modulith.ApplicationModule(displayName = "Crypto")
package de.makibytes.registerwerk.crypto;
