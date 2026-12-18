# Mihon extension API

The classes in `eu.kanade.tachiyomi` are what Mihon extensions (such as Keiyoushi's)
are built against: [extensions-lib](https://github.com/keiyoushi/extensions-lib) 1.6.
Extensions are compiled against stubs of these classes and call the app's copies at
run time, so their package names, signatures and default arguments must stay exactly
as they are in extensions-lib. Don't rename, move or change them.

extensions-lib and Mihon, whose implementations these follow, are under the
Apache License 2.0 (https://www.apache.org/licenses/LICENSE-2.0).
