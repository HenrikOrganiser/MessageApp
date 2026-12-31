// The program that runs on the Raspberry Pi.
//
//	server run     -data DIR -listen 127.0.0.1:8080 [-firebase KEYFILE]
//	server setup   -data DIR -url https://ADDRESS [-app-values FILE]
//	server devices -data DIR
//	server remove  -data DIR -device ID
//
// setup, devices and remove need the service to be stopped while they run.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"rsc.io/qr"

	"messageapp/core"
	"messageapp/server"
)

func main() {
	log.SetFlags(0)
	if len(os.Args) < 2 {
		log.Fatal("usage: server run|setup|devices|remove [options]")
	}
	fs := flag.NewFlagSet(os.Args[1], flag.ExitOnError)
	data := fs.String("data", "data", "folder for the encrypted messages")
	listen := fs.String("listen", "127.0.0.1:8080", "address to listen on")
	firebase := fs.String("firebase", "", "Firebase service account file, for wake-up signals")
	url := fs.String("url", "", "public https address of this server")
	values := fs.String("app-values", "", "JSON file with the Firebase app values for the phones")
	asText := fs.Bool("text", false, "setup: print the code as text instead of a QR code")
	dev := fs.String("device", "", "device to remove")
	fs.Parse(os.Args[2:])

	var push server.Pusher
	if *firebase != "" {
		f, err := server.NewFCM(*firebase)
		if err != nil {
			log.Fatal(err)
		}
		push = f
	}
	s, err := server.New(*data, push)
	if err != nil {
		log.Fatal(err)
	}
	switch os.Args[1] {
	case "run":
		err = run(s, *listen)
	case "setup":
		err = setup(s, *url, *values, *asText)
	case "devices":
		fmt.Printf("%d devices are registered\n", s.Devices())
	case "remove":
		if !core.ValidID(*dev) {
			err = errors.New("give the device with -device")
		} else {
			err = s.RemoveDevice(*dev)
		}
	default:
		err = errors.New("unknown command")
	}
	s.Close()
	if err != nil {
		log.Fatal(err)
	}
}

func run(s *server.Server, listen string) error {
	h := &http.Server{Addr: listen, Handler: s, ReadHeaderTimeout: 10 * time.Second,
		ReadTimeout: 2 * time.Minute, IdleTimeout: 2 * time.Minute, MaxHeaderBytes: 16 << 10}
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	go func() {
		<-ctx.Done()
		c, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if h.Shutdown(c) != nil {
			h.Close()
		}
	}()
	log.Printf("listening on %s", listen)
	if err := h.ListenAndServe(); !errors.Is(err, http.ErrServerClosed) {
		return err
	}
	return nil
}

func setup(s *server.Server, url, values string, asText bool) error {
	code, err := s.NewCode()
	if err != nil {
		return err
	}
	in := core.Setup{URL: url, Code: code}
	if values != "" {
		if in.Push, err = os.ReadFile(values); err != nil {
			return err
		}
	}
	raw, err := json.Marshal(in)
	if err != nil {
		return err
	}
	text, err := core.EncodeSetup(string(raw))
	if err != nil {
		return err
	}
	if _, err := core.DecodeSetup(text); err != nil || url == "" {
		return errors.New("give the server's https address with -url")
	}
	if asText {
		fmt.Println(text)
		return nil
	}
	c, err := qr.Encode(text, qr.L)
	if err != nil {
		return err
	}
	at := func(x, y int) bool { return x >= 0 && y >= 0 && x < c.Size && y < c.Size && c.Black(x, y) }
	for y := -2; y < c.Size+2; y += 2 {
		for x := -2; x < c.Size+2; x++ {
			// Light on dark terminals: a filled character is a white square.
			fmt.Print(map[[2]bool]string{{false, false}: "█", {false, true}: "▀", {true, false}: "▄", {true, true}: " "}[[2]bool{at(x, y), at(x, y+1)}])
		}
		fmt.Println()
	}
	fmt.Println("\nScan this with the app within 30 minutes. It works once.")
	return nil
}
