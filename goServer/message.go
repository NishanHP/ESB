package main

import (
	"encoding/json"
	"fmt"
	"io"
)

// Message types and reply statuses of the WMS protocol.
const (
	typeAddPackages = "ADD_PACKAGES"
	typeCancelOrder = "CANCEL_ORDER"
	typeOrderReady  = "ORDER_READY"

	statusOK       = "OK"
	statusRejected = "REJECTED"  // don't send it again
	statusNotFound = "NOT_FOUND" // the WMS doesn't know the order
	statusRetry    = "RETRY"     // send it again later
)

type message struct {
	ID         string       `json:"id"` // a reply carries the ID of its request
	Type       string       `json:"type,omitempty"`
	OrderID    string       `json:"orderId,omitempty"`
	CustomerID string       `json:"customerId,omitempty"`
	Packages   []wmsPackage `json:"packages,omitempty"`
	Status     string       `json:"status,omitempty"` // replies only
	Message    string       `json:"message,omitempty"`
}

type wmsPackage struct {
	PackageID  string   `json:"packageId"`
	Weight     *float64 `json:"weight,omitempty"`
	Dimensions *string  `json:"dimensions,omitempty"`
}

func readMessage(r io.Reader) (message, error) {
	body, err := readFrame(r)
	if err != nil {
		return message{}, err
	}
	var m message
	if err := json.Unmarshal(body, &m); err != nil {
		return message{}, fmt.Errorf("%w: %v", errBadFrame, err)
	}
	return m, nil
}

func writeMessage(w io.Writer, m message) error {
	body, err := json.Marshal(m)
	if err != nil {
		return err
	}
	return writeFrame(w, body)
}
