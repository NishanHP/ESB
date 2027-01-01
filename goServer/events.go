package main

import (
	"context"
	"errors"
	"io"
	"log"
	"net"
	"time"

	"wms-gateway/wmspb"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
)

const idleTimeout = 5 * time.Minute

// eventServer accepts connections from the WMS and passes its events to the ESB.
type eventServer struct {
	esb     wmspb.WarehouseEventsClient
	timeout time.Duration
}

// serve returns when the listener is closed.
func (s *eventServer) serve(listener net.Listener) {
	for {
		conn, err := listener.Accept()
		if errors.Is(err, net.ErrClosed) {
			return
		}
		if err != nil {
			log.Printf("accept failed: %v", err)
			time.Sleep(100 * time.Millisecond) // such as too many open files
			continue
		}
		go s.handle(conn)
	}
}

func (s *eventServer) handle(conn net.Conn) {
	defer conn.Close()
	for {
		if err := conn.SetDeadline(time.Now().Add(idleTimeout)); err != nil {
			return
		}
		event, err := readMessage(conn)
		if err != nil {
			// After a bad frame there is no way to tell where the next one starts, so close
			if !errors.Is(err, io.EOF) {
				log.Printf("closing WMS connection: %v", err)
			}
			return
		}
		reply := s.process(event)
		reply.ID = event.ID
		if err := writeMessage(conn, reply); err != nil {
			log.Printf("could not reply to the WMS: %v", err)
			return
		}
	}
}

// process replies OK only after the ESB has stored the event. Otherwise the WMS must send it again.
func (s *eventServer) process(event message) message {
	if event.Type != typeOrderReady {
		return message{Status: statusRejected, Message: "unknown type " + event.Type}
	}

	packages := make([]*wmspb.PackedParcel, 0, len(event.Packages))
	for _, p := range event.Packages {
		packages = append(packages, &wmspb.PackedParcel{
			PackageId: p.PackageID, WeightKg: p.WeightKg, Dimensions: p.Dimensions,
		})
	}

	ctx, cancel := context.WithTimeout(context.Background(), s.timeout)
	defer cancel()
	_, err := s.esb.OrderReady(ctx, &wmspb.OrderReadyRequest{OrderId: event.OrderID, Packages: packages})
	log.Printf("%s %s: %s", event.Type, event.OrderID, status.Code(err))

	switch status.Code(err) {
	case codes.OK:
		return message{Status: statusOK}
	case codes.InvalidArgument:
		return message{Status: statusRejected, Message: status.Convert(err).Message()}
	default:
		return message{Status: statusRetry, Message: status.Convert(err).Message()}
	}
}
