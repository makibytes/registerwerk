package de.makibytes.registerwerk.chain.web.dto;

import jakarta.validation.constraints.NotNull;

/** Confirms (or withdraws) that a chain runs the Glamsterdam EVM rules. */
public record ChainAmsterdamSupportRequest(@NotNull Boolean supported) {}
