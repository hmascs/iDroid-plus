// SPDX-License-Identifier: GPL-3.0-or-later

//go:build !linux

package main

import "errors"

func userData([]string) error { return errors.New("user data operations require Linux or Android") }
func migrateData(string, string, string) error {
	return errors.New("system upgrade requires Linux or Android")
}
