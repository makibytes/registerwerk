package de.makibytes.registerwerk.audit.api;

import java.time.Instant;

/**
 * One evidence renewal of the audit trail, with everything needed to check it outside Registerwerk: the statement
 * that was signed, the signature, and the RFC 3161 token over {@code timestampedData} (for example with
 * {@code openssl ts -verify -data <timestampedData> -in <token> -CAfile <tsa-ca>}).
 *
 * @param signatureStanding EVIDENCE, NOT_EVIDENCE or INVALID: what the renewal's own signature is worth now
 * @param carrying          the newest renewal whose own signature still counts
 * @param carried           covered by the carrying renewal (or the carrying one itself): its anchors and the chain up to
 *                          its tip stay evidence even where their own signatures no longer count
 */
public record EvidenceRenewalView(long renewalNo, Instant renewedAt, String reason, String digestAlgorithm, int anchors,
                                  Long tipSequenceNo, String merkleRootHex, String statementBase64, String signatureBase64,
                                  String signatureStanding, String signatureProblem, String timestampTokenBase64,
                                  String timestampedDataBase64, Instant timestampTime, String timestampAuthority,
                                  String timestampProblem, boolean carrying, boolean carried) {
}
