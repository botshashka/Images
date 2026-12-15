Custom Images
=========

TODO basic description of plugin use

* Bullet points
* Of plugin use cases

Images is open source! We welcome contributions; the project is licensed using the MIT License.

BlueMap
-------

If [BlueMap](https://bluemap.bluecolored.de) is installed, the placed images are
also rendered onto the web map as real textured surfaces in the 3D view, in the
same position, size and orientation they hang in the world.

Nothing about the images exists in the world data — they are item frames and maps
that are sent to players directly — so they are exported as textures and geometry
which a small script, registered with the web app, draws into the scene.

The images are grouped into square cells of the world and the images of each cell
are packed into as few texture atlases as they fit into. Only the cells near the
camera are ever downloaded, held on the GPU or drawn, and every image in a cell
that shares an atlas is drawn as a single mesh, so the cost in the browser is set
by how many images are in view rather than by how many exist. Thousands of images
across a server are fine.

Some notes:

* The pixels come from the maps that are sent to players, so the web map shows
  exactly what is visible in game, including the map color palette.
* The images are drawn unlit, like BlueMap's own markers, so they are not shaded
  by world lighting.
* A cell is exported once its images have stopped changing, so bulk commands
  result in a single export rather than one per image. Only the cells that
  actually changed are rewritten, so an image that repaints continuously costs
  its own cell and holds up nothing else.
* Everything is configurable under `bluemap` in `config.yml`, including the
  resolution the images are exported at, how far they are rendered and how much
  graphics memory they are allowed to use.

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