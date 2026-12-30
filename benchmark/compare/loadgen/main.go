// Command bench is the benchmark's mock upstream and load generator.
package main

import (
	"log"
	"os"
)

func main() {
	if len(os.Args) < 2 {
		log.Fatal("usage: bench stub|load [flags]")
	}
	switch os.Args[1] {
	case "stub":
		serveStub(os.Args[2:])
	case "load":
		runLoad(os.Args[2:])
	default:
		log.Fatalf("unknown command %q", os.Args[1])
	}
}
