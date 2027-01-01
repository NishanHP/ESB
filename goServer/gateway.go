package main

import (
	"context"
	"crypto/rand"
	"errors"
	"log"
	"net"
	"time"

	"wms-gateway/wmspb"

	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/status"
)

// gateway turns the ESB's gRPC calls into WMS messages over TCP.
// It keeps no state: retries and progress belong to the ESB.
type gateway struct {
	wmspb.UnimplementedWmsGatewayServer
	wmsAddr string
	timeout time.Duration
}

func (g *gateway) AddPackages(ctx context.Context, in *wmspb.AddPackagesRequest) (*wmspb.AddPackagesResponse, error) {
	if in.GetOrderId() == "" || len(in.GetPackages()) == 0 {
		return nil, status.Error(codes.InvalidArgument, "order_id and packages are required")
	}
	packages := make([]wmsPackage, 0, len(in.GetPackages()))
	for _, p := range in.GetPackages() {
		packages = append(packages, wmsPackage{PackageID: p.GetPackageId(), Weight: p.Weight, Dimensions: p.Dimensions})
	}
	err := g.call(ctx, message{
		Type: typeAddPackages, OrderID: in.GetOrderId(), CustomerID: in.GetCustomerId(), Packages: packages,
	})
	if err != nil {
		return nil, err
	}
	return &wmspb.AddPackagesResponse{}, nil
}

func (g *gateway) CancelOrder(ctx context.Context, in *wmspb.CancelOrderRequest) (*wmspb.CancelOrderResponse, error) {
	if in.GetOrderId() == "" {
		return nil, status.Error(codes.InvalidArgument, "order_id is required")
	}
	if err := g.call(ctx, message{Type: typeCancelOrder, OrderID: in.GetOrderId()}); err != nil {
		return nil, err
	}
	return &wmspb.CancelOrderResponse{}, nil
}

// call sends one request and waits for its reply. The error is always a gRPC status.
func (g *gateway) call(ctx context.Context, request message) error {
	request.ID = rand.Text()
	reply, err := g.exchange(ctx, request)
	if err != nil {
		log.Printf("%s %s failed: %v", request.Type, request.OrderID, err)
		return toStatus(err)
	}

	log.Printf("%s %s: %s %s", request.Type, request.OrderID, reply.Status, reply.Message)
	switch reply.Status {
	case statusOK:
		return nil
	case statusRejected:
		return status.Error(codes.FailedPrecondition, reply.Message)
	case statusNotFound:
		return status.Error(codes.NotFound, reply.Message)
	default:
		return status.Errorf(codes.Internal, "WMS replied %q: %s", reply.Status, reply.Message)
	}
}

// exchange uses a new connection for each request, so a dead connection can never be reused.
func (g *gateway) exchange(ctx context.Context, request message) (message, error) {
	ctx, cancel := context.WithTimeout(ctx, g.timeout)
	defer cancel()

	var dialer net.Dialer
	conn, err := dialer.DialContext(ctx, "tcp", g.wmsAddr)
	if err != nil {
		return message{}, err
	}
	defer conn.Close()
	if deadline, ok := ctx.Deadline(); ok {
		if err := conn.SetDeadline(deadline); err != nil {
			return message{}, err
		}
	}

	if err := writeMessage(conn, request); err != nil {
		return message{}, err
	}
	reply, err := readMessage(conn)
	if err != nil {
		return message{}, err
	}
	if reply.ID != request.ID {
		return message{}, errors.Join(errBadFrame, errors.New("reply belongs to another request"))
	}
	return reply, nil
}

func toStatus(err error) error {
	var netErr net.Error
	switch {
	case errors.Is(err, errBadFrame):
		return status.Errorf(codes.Internal, "WMS sent something unreadable: %v", err)
	case errors.As(err, &netErr) && netErr.Timeout():
		return status.Errorf(codes.DeadlineExceeded, "WMS did not answer in time: %v", err)
	default:
		return status.Errorf(codes.Unavailable, "WMS can't be reached: %v", err)
	}
}
