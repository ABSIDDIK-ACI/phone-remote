package main

import "testing"

func TestTarget(t *testing.T) {
	for q, want := range map[string]string{
		"https://example.com/a?b=c": "https://example.com/a?b=c", ` "D:\Work\Report 1.xlsx" `: `D:\Work\Report 1.xlsx`, "c:/Users": `c:\Users`, `C:\`: `C:\`,
		"": "", `\\server\share`: "", "//server/share": "", "file:///C:/x": "", "javascript:alert(1)": "", "ms-settings:": "", "https://": "", "https://a@b.com": "", "report.xlsx": "",
		`C:x`: "", `C:\a:b`: "", "calc.exe": "", `C:\a" /x`: "", "C:\\a\n": "C:\\a",
	} {
		if got, err := target(q); got != want || (err == nil) != (want != "") {
			t.Errorf("%q: %q %v", q, got, err)
		}
	}
}
