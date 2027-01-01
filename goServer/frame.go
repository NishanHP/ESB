package main

import (
	"encoding/binary"
	"errors"
	"fmt"
	"io"
)

// A WMS frame is a 4-byte big-endian length, then that many bytes of JSON.
const (
	headerSize   = 4
	maxFrameSize = 1 << 20 // stops a corrupt length from using up the memory
)

var errBadFrame = errors.New("bad frame")

// readFrame returns io.EOF only if the connection was closed between two frames.
func readFrame(r io.Reader) ([]byte, error) {
	// TCP is a stream: one read can return part of a frame, so always read exactly what is needed
	var header [headerSize]byte
	if _, err := io.ReadFull(r, header[:]); err != nil {
		return nil, err
	}

	size := binary.BigEndian.Uint32(header[:])
	if size == 0 || size > maxFrameSize {
		return nil, fmt.Errorf("%w: length %d", errBadFrame, size)
	}

	body := make([]byte, size)
	if _, err := io.ReadFull(r, body); err != nil {
		if errors.Is(err, io.EOF) {
			err = io.ErrUnexpectedEOF
		}
		return nil, err
	}
	return body, nil
}

func writeFrame(w io.Writer, body []byte) error {
	if len(body) == 0 || len(body) > maxFrameSize {
		return fmt.Errorf("%w: length %d", errBadFrame, len(body))
	}
	frame := make([]byte, headerSize+len(body))
	binary.BigEndian.PutUint32(frame, uint32(len(body))) //nolint:gosec // at most maxFrameSize
	copy(frame[headerSize:], body)
	_, err := w.Write(frame)
	return err
}
