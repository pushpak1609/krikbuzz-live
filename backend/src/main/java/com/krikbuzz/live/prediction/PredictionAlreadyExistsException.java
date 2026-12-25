package com.krikbuzz.live.prediction;

public class PredictionAlreadyExistsException extends RuntimeException {
    public PredictionAlreadyExistsException(String message) {
        super(message);
    }
}
