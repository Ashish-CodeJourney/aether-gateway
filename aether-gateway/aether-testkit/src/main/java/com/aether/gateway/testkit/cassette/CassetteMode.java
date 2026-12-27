package com.aether.gateway.testkit.cassette;

/** What a cassette session does with the requests it sees. */
public enum CassetteMode {

    /** Answers from the cassette and never calls a provider. The default. */
    REPLAY,

    /** Calls the real providers and writes a new cassette, replacing any that exists. */
    RECORD,

    /** Replays when the cassette exists and records when it does not. */
    RECORD_MISSING
}
