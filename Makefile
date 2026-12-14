.PHONY: build check

build:
	./gradlew assembleDebug

check:
	./gradlew lintDebug


.PHONY: db
db: ; @cat -- README.md
