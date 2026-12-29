#!/bin/sh
# Chromium's date and time fields follow the Mac's own region, whatever Playwright's locale says.
# As the renderer's prefix (see playwright.config.ts) this gives its pages an American Mac.
exec "$@" -AppleLocale en_US
