package main

import (
	"context"
	"net"
	"testing"
	"time"

	"wms-gateway/wmspb"

	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
)

// fakeWMS answers each connection with handle.
func fakeWMS(t *testing.T, handle func(net.Conn)) *gateway {
	t.Helper()
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { listener.Close() })
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			go func() {
				defer conn.Close()
				handle(conn)
			}()
		}
	}()
	return &gateway{wmsAddr: listener.Addr().String(), timeout: 300 * time.Millisecond}
}

func TestAddOrderReachesTheWMS(t *testing.T) {
	received := make(chan message, 1)
	g := fakeWMS(t, func(conn net.Conn) {
		m, _ := readMessage(conn)
		received <- m
		writeMessage(conn, message{ID: m.ID, Status: statusOK})
	})

	_, err := g.AddOrder(context.Background(), &wmspb.AddOrderRequest{
		OrderId: "O1", CustomerId: "C1", Items: []*wmspb.PickItem{{ItemId: "I1", Name: "Laptop", Quantity: 2}},
	})
	if err != nil {
		t.Fatal(err)
	}
	m := <-received
	if m.Type != typeAddOrder || m.OrderID != "O1" || m.CustomerID != "C1" ||
		len(m.Items) != 1 || m.Items[0] != (wmsItem{ItemID: "I1", Name: "Laptop", Quantity: 2}) {
		t.Fatalf("unexpected message: %+v", m)
	}
}

func TestWMSAnswersKeepTheirMeaning(t *testing.T) {
	reply := func(status string) func(net.Conn) {
		return func(conn net.Conn) {
			m, _ := readMessage(conn)
			writeMessage(conn, message{ID: m.ID, Status: status})
		}
	}
	tests := map[string]struct {
		handle func(net.Conn)
		want   codes.Code
	}{
		"ok":           {reply(statusOK), codes.OK},
		"rejected":     {reply(statusRejected), codes.FailedPrecondition},
		"not found":    {reply(statusNotFound), codes.NotFound},
		"other status": {reply("BROKEN"), codes.Internal},
		"no answer":    {func(conn net.Conn) { readMessage(conn); time.Sleep(time.Second) }, codes.DeadlineExceeded},
		"hangs up":     {func(conn net.Conn) { readMessage(conn) }, codes.Unavailable},
		"garbage":      {func(conn net.Conn) { readMessage(conn); writeFrame(conn, []byte("not json")) }, codes.Internal},
		"wrong reply id": {func(conn net.Conn) {
			readMessage(conn)
			writeMessage(conn, message{ID: "other", Status: statusOK})
		}, codes.Internal},
	}
	for name, test := range tests {
		t.Run(name, func(t *testing.T) {
			_, err := fakeWMS(t, test.handle).CancelOrder(context.Background(), &wmspb.CancelOrderRequest{OrderId: "O1"})
			if got := status.Code(err); got != test.want {
				t.Fatalf("got %v (%v), want %v", got, err, test.want)
			}
		})
	}
}

func TestUnreachableWMSIsUnavailable(t *testing.T) {
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := listener.Addr().String()
	listener.Close()

	g := &gateway{wmsAddr: addr, timeout: time.Second}
	_, err = g.CancelOrder(context.Background(), &wmspb.CancelOrderRequest{OrderId: "O1"})
	if got := status.Code(err); got != codes.Unavailable {
		t.Fatalf("got %v (%v), want Unavailable", got, err)
	}
}

type fakeESB struct{ err error }

func (f fakeESB) OrderReady(context.Context, *wmspb.OrderReadyRequest, ...grpc.CallOption) (*wmspb.OrderReadyResponse, error) {
	return &wmspb.OrderReadyResponse{}, f.err
}

type recordingESB struct{ received *wmspb.OrderReadyRequest }

func (r *recordingESB) OrderReady(_ context.Context, in *wmspb.OrderReadyRequest, _ ...grpc.CallOption) (*wmspb.OrderReadyResponse, error) {
	r.received = in
	return &wmspb.OrderReadyResponse{}, nil
}

func TestReadyEventCarriesThePackages(t *testing.T) {
	esb := &recordingESB{}
	reply := (&eventServer{esb: esb, timeout: time.Second}).process(message{
		Type: typeOrderReady, OrderID: "O1",
		Packages: []wmsPackage{{PackageID: "P1", WeightKg: 2.5, Dimensions: "40x30x10"}},
	})
	if reply.Status != statusOK {
		t.Fatalf("unexpected reply: %+v", reply)
	}
	got := esb.received.GetPackages()
	if esb.received.GetOrderId() != "O1" || len(got) != 1 || got[0].GetPackageId() != "P1" ||
		got[0].GetWeightKg() != 2.5 || got[0].GetDimensions() != "40x30x10" {
		t.Fatalf("unexpected event: %v", esb.received)
	}
}

func TestReadyEventIsConfirmedOnlyAfterTheESBStoredIt(t *testing.T) {
	tests := map[string]struct {
		esb  error
		want string
	}{
		"stored":   {nil, statusOK},
		"invalid":  {status.Error(codes.InvalidArgument, "no order"), statusRejected},
		"esb down": {status.Error(codes.Unavailable, "down"), statusRetry},
		"timeout":  {status.Error(codes.DeadlineExceeded, "slow"), statusRetry},
	}
	for name, test := range tests {
		t.Run(name, func(t *testing.T) {
			wms, gatewaySide := net.Pipe()
			defer wms.Close()
			go (&eventServer{esb: fakeESB{test.esb}, timeout: time.Second}).handle(gatewaySide)

			// Two events on one connection
			for _, id := range []string{"1", "2"} {
				if err := writeMessage(wms, message{ID: id, Type: typeOrderReady, OrderID: "O1"}); err != nil {
					t.Fatal(err)
				}
				reply, err := readMessage(wms)
				if err != nil || reply.ID != id || reply.Status != test.want {
					t.Fatalf("got %+v, %v, want status %s", reply, err, test.want)
				}
			}
		})
	}
}
