//go:build !unix

package main

import "sync"

var testWriteMu sync.Mutex

func (d device) withWriteLock(fn func() (any, error)) (any, error) {
	testWriteMu.Lock()
	defer testWriteMu.Unlock()
	return fn()
}
