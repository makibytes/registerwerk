package de.makibytes.registerwerk.registertransfer.api;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** Since when on-chain movements are watched because a holder signature algorithm is declared broken. */
@Entity
@Table(name = "register_divergence_watch")
public class RegisterDivergenceWatch {

    @Id
    private String algorithm;

    @Column(nullable = false)
    private Instant since;

    protected RegisterDivergenceWatch() {}

    public RegisterDivergenceWatch(String algorithm, Instant since) {
        this.algorithm = algorithm;
        this.since = since;
    }

    public String getAlgorithm() { return algorithm; }
    public Instant getSince() { return since; }
}
