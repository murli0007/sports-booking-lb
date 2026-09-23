package com.example.load_balancer;

public class NoHealthyBackendException extends RuntimeException {
    public NoHealthyBackendException() { super("No healthy backend servers are available"); }
}
