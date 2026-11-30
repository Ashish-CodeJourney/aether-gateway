package com.aether.cli;

public final class Main {

    private Main() {
    }

    public static void main(String[] args) {
        System.exit(Aether.run(args, Environment.system(), System.out, System.err));
    }
}
