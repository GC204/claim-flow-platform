package com.gc204.claimflow.adjudication.model;

public interface ClaimReceivedProcessor {
    void process(String message);
}
