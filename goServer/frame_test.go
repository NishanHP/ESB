package main

import (
	"bytes"
	"errors"
	"io"
	"testing"
	"testing/iotest"
)

func TestFramesSurviveSplitAndJoinedReads(t *testing.T) {
	var stream bytes.Buffer
	for _, body := range []string{"first", "second"} {
		if err := writeFrame(&stream, []byte(body)); err != nil {
			t.Fatal(err)
		}
	}
	// Both frames are in one buffer, and each read returns a single byte
	r := iotest.OneByteReader(&stream)
	for _, want := range []string{"first", "second"} {
		got, err := readFrame(r)
		if err != nil || string(got) != want {
			t.Fatalf("got %q, %v, want %q", got, err, want)
		}
	}
	if _, err := readFrame(r); !errors.Is(err, io.EOF) {
		t.Fatalf("got %v, want io.EOF after the last frame", err)
	}
}

func TestLengthIsBigEndian(t *testing.T) {
	var out bytes.Buffer
	if err := writeFrame(&out, []byte("hi")); err != nil {
		t.Fatal(err)
	}
	if want := []byte{0, 0, 0, 2, 'h', 'i'}; !bytes.Equal(out.Bytes(), want) {
		t.Fatalf("got %v, want %v", out.Bytes(), want)
	}
}

func TestBadFramesAreRefused(t *testing.T) {
	tests := map[string]struct {
		in   []byte
		want error
	}{
		"huge length":    {[]byte{0xff, 0xff, 0xff, 0xff}, errBadFrame},
		"zero length":    {[]byte{0, 0, 0, 0}, errBadFrame},
		"cut off header": {[]byte{0, 0}, io.ErrUnexpectedEOF},
		"missing body":   {[]byte{0, 0, 0, 5}, io.ErrUnexpectedEOF},
		"cut off body":   {[]byte{0, 0, 0, 5, 'h', 'i'}, io.ErrUnexpectedEOF},
	}
	for name, test := range tests {
		t.Run(name, func(t *testing.T) {
			if _, err := readFrame(bytes.NewReader(test.in)); !errors.Is(err, test.want) {
				t.Fatalf("got %v, want %v", err, test.want)
			}
		})
	}
}
