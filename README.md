Custom Images
=========

TODO basic description of plugin use

* Bullet points
* Of plugin use cases

Images is open source! We welcome contributions; the project is licensed using the MIT License.

Compiling
---------

1. Ensure that you have the project setup properly with Maven
2. Compile from the parent project of Images that all modules are contained within
3. Run `mvn clean package`

Each version module compiles against `org.spigotmc:spigot`, which is never published to a
repository and has to be installed into the local repository by
[BuildTools](https://www.spigotmc.org/wiki/buildtools/) for every single version, for example:

    java -jar BuildTools.jar --rev 26.2 --remapped

Since that is a lot of versions to build, the `modern` profile builds only the currently
relevant versions (26.x) and needs just those installed:

    mvn -P modern clean package

The resulting plugin is identical other than that it only supports the versions it built.

Contributing
------------

We happily accept contributions, especially through pull requests on GitHub.
Submissions must be licensed under the MIT License.

Please read [CONTRIBUTING.md](CONTRIBUTING.md) for important guidelines to follow.

Links
-----

* [Visit our plugin page](https://www.spigotmc.org/resources/custom-images.53036/)