# gravel

A claude code MCP for Minecraft Java Edition 1.21 to 26.4.1

## Project Working Guidelines
- Before adding a new tool, see if it can be added to an existing tool. Or make an exisiting tool more abstract to encompass the new functionality.
- Gravel builds for several Minecraft versions with Stonecutter (see README "Minecraft versions"). The code in `src/` is for 26.3. When a Minecraft call is different in an older version, put it in `client/compat/Compat.java` with `//?` conditions, and do not add conditions in many files.
- After a change, build all versions (`./gradlew build`). The tests of each version also apply all mixins.
