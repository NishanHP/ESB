// The WMS gateway translates between the ESB (gRPC) and the WMS (length-prefixed JSON over TCP).
package main

//go:generate protoc -I ../proto --go_out=. --go_opt=module=wms-gateway --go-grpc_out=. --go-grpc_opt=module=wms-gateway ../proto/wms_gateway.proto

import (
	"context"
	"log"
	"net"
	"os"
	"os/signal"
	"syscall"
	"time"

	"wms-gateway/wmspb"

	"google.golang.org/grpc"
	"google.golang.org/grpc/backoff"
	"google.golang.org/grpc/credentials/insecure"
)

func main() {
	grpcAddr := env("GRPC_ADDR", ":9090")     // the ESB calls this
	eventsAddr := env("EVENTS_ADDR", ":7001") // the WMS connects to this
	wmsAddr := env("WMS_ADDR", "localhost:7000")
	esbAddr := env("ESB_ADDR", "localhost:9091")

	// gRPC waits up to 2 minutes between reconnects by default, which is too long after an ESB restart
	retry := backoff.DefaultConfig
	retry.MaxDelay = 5 * time.Second
	esbConn, err := grpc.NewClient(esbAddr,
		grpc.WithTransportCredentials(insecure.NewCredentials()),
		grpc.WithConnectParams(grpc.ConnectParams{Backoff: retry, MinConnectTimeout: 5 * time.Second}))
	if err != nil {
		log.Fatalf("invalid ESB address: %v", err)
	}
	defer esbConn.Close()

	eventsListener, err := net.Listen("tcp", eventsAddr)
	if err != nil {
		log.Fatalf("can't listen for WMS events: %v", err)
	}
	events := &eventServer{esb: wmspb.NewWarehouseEventsClient(esbConn), timeout: 10 * time.Second}
	go events.serve(eventsListener)

	grpcListener, err := net.Listen("tcp", grpcAddr)
	if err != nil {
		log.Fatalf("can't listen for the ESB: %v", err)
	}
	server := grpc.NewServer()
	// Shorter than the ESB's own 5-second limit, so the ESB gets the real reason
	wmspb.RegisterWmsGatewayServer(server, &gateway{wmsAddr: wmsAddr, timeout: 4 * time.Second})

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go func() {
		<-ctx.Done()
		log.Print("shutting down")
		_ = eventsListener.Close()
		server.GracefulStop()
	}()

	log.Printf("gRPC on %s, WMS events on %s, WMS at %s, ESB at %s", grpcAddr, eventsAddr, wmsAddr, esbAddr)
	if err := server.Serve(grpcListener); err != nil {
		log.Fatalf("gRPC server failed: %v", err)
	}
}

func env(name, fallback string) string {
	if value := os.Getenv(name); value != "" {
		return value
	}
	return fallback
}
