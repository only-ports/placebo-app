package core

import (
	"context"
	"errors"
	"fmt"
	"net"
	"strconv"

	"github.com/only-ports/placebo"
)

// Problem is an error with a permanent code. The app puts the text to it, in the language of the person.
type Problem struct {
	Code   string            `json:"code"`
	Values map[string]string `json:"values,omitempty"`
}

func (p *Problem) Error() string { return fmt.Sprint(p.Code, " ", p.Values) }

func problem(code string, values ...any) *Problem {
	p := &Problem{Code: code}
	for i := 0; i+1 < len(values); i += 2 {
		if p.Values == nil {
			p.Values = map[string]string{}
		}
		p.Values[fmt.Sprint(values[i])] = fmt.Sprint(values[i+1])
	}
	return p
}

// CodeOf returns the code of an error, or an empty text.
func CodeOf(err error) string {
	var p *Problem
	if errors.As(err, &p) {
		return p.Code
	}
	return ""
}

// AsProblem finds out what an error means for a person.
func AsProblem(err error) *Problem {
	var p *Problem
	var e *placebo.Error
	var name *net.DNSError
	switch {
	case err == nil:
		return nil
	case errors.As(err, &p):
		return p
	case errors.As(err, &e):
		switch e.Reason {
		case placebo.ReasonKey:
			return problem("access-unknown")
		case placebo.ReasonEnded:
			return problem("access-ended", "since", strconv.FormatInt(e.Ended.Unix(), 10))
		case placebo.ReasonCertificate:
			return problem("certificate-wrong")
		case placebo.ReasonVersion:
			if e.Newest < placebo.Version {
				return problem("server-old")
			}
			return problem("app-old")
		}
	case errors.As(err, &name):
		return problem("name-not-found", "name", name.Name)
	case errors.Is(err, context.DeadlineExceeded), errors.Is(err, context.Canceled):
	}
	return problem("no-answer")
}

// isFinal tells that trying again makes no sense until something is changed by a person.
func (p *Problem) isFinal() bool {
	switch p.Code {
	case "access-unknown", "access-ended", "certificate-wrong", "server-old", "app-old":
		return true
	}
	return false
}
