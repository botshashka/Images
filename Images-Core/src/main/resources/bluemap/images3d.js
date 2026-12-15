/*
 * MIT License
 *
 * Copyright (c) 2020 Mark
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */

/*
 * Renders the images placed by the Images plugin into the BlueMap web app as
 * real, textured surfaces in the 3D scene.
 *
 * The plugin exports the images of every world grouped into square cells and
 * packs the images of each cell into as few texture atlases as they fit into.
 * Only the cells that are close to the camera are ever fetched, uploaded to
 * the GPU or drawn, and every image within a cell that shares an atlas is
 * merged into a single mesh, so the cost of drawing them does not grow with
 * the number of images that exist; only with how many are actually in view.
 */
(function () {
    "use strict";

    var ASSETS = "assets/images3d/";
    /** Milliseconds between checks of which cells are in range. */
    var UPDATE_INTERVAL = 250;
    /** Milliseconds between checks for images that changed on the server. */
    var RELOAD_INTERVAL = 60000;
    /**
     * Milliseconds to wait before asking again for something that could not be
     * fetched. The assets exist before anything names them and are only
     * removed once nothing does, so a failure means the server has not
     * exported yet, or the web root is briefly unreadable.
     */
    var RETRY_INTERVAL = 5000;

    var THREE = null;
    var bluemap = null;
    var root = null;
    var index = null;
    var world = null;
    var worldDirectory = null;
    var worldLoading = false;
    var started = false;
    var updateScheduled = false;
    /**
     * Bumped whenever what should be on screen changes. Everything fetched
     * captures it and gives up if it no longer matches, so a slow response
     * can never be applied on top of a newer one.
     */
    var generation = 0;
    /** Loaded cells, keyed by world directory as well as cell name: the names
     * are positional and every world has a cell called c0_0. */
    var cells = new Map();
    var failures = new Map();

    function waitFor(supplier, timeout) {
        return new Promise(function (resolve, reject) {

            var started = Date.now();
            (function poll() {

                var value = supplier();
                if (value) {
                    resolve(value);
                } else if (Date.now() - started > timeout) {
                    reject(new Error("timed out waiting for the BlueMap web app"));
                } else {
                    setTimeout(poll, 100);
                }
            })();
        });
    }

    function json(url) {
        return fetch(url).then(function (response) {

            if (!response.ok) {
                throw new Error(url + ": " + response.status);
            }

            return response.json();
        });
    }

    /**
     * The distance from a point to the closest point of a bounding box that is
     * given as [minX, minY, minZ, maxX, maxY, maxZ].
     */
    function distanceToBounds(position, bounds) {

        var x = Math.max(bounds[0] - position.x, 0, position.x - bounds[3]);
        var y = Math.max(bounds[1] - position.y, 0, position.y - bounds[4]);
        var z = Math.max(bounds[2] - position.z, 0, position.z - bounds[5]);
        return Math.sqrt(x * x + y * y + z * z);
    }

    /**
     * Build the texture for an atlas page.
     *
     * The color space is matched to whatever the renderer outputs so that the
     * pixels end up on the screen exactly as they were exported, no matter
     * which version of three.js the web app is built against.
     */
    function texture(url) {
        return new THREE.TextureLoader().loadAsync(url).then(function (texture) {

            var renderer = bluemap.mapViewer.renderer;
            if ("outputColorSpace" in renderer && "colorSpace" in texture) {
                texture.colorSpace = renderer.outputColorSpace;
            } else if ("outputEncoding" in renderer) {
                texture.encoding = renderer.outputEncoding;
            }

            texture.magFilter = THREE.NearestFilter;
            texture.minFilter = THREE.LinearMipmapLinearFilter;
            texture.wrapS = THREE.ClampToEdgeWrapping;
            texture.wrapT = THREE.ClampToEdgeWrapping;
            texture.generateMipmaps = true;
            texture.anisotropy = 4;
            return texture;
        });
    }

    /**
     * Merge every image of a cell that shares an atlas page into one mesh.
     *
     * Each image is a quad anchored at its top left corner that spans the
     * across axis for its width and the down axis for its height, which is
     * exactly how the item frames it is made of are laid out in the world.
     */
    function build(images, page, map) {

        var count = images.length;
        var positions = new Float32Array(count * 4 * 3);
        var uvs = new Float32Array(count * 4 * 2);
        var indices = count * 4 > 65535 ?
            new Uint32Array(count * 6) : new Uint16Array(count * 6);

        for (var i = 0; i < count; i++) {

            var image = images[i];
            var origin = image.o, across = image.a, down = image.d;
            var width = image.s[0], height = image.s[1];
            for (var corner = 0; corner < 4; corner++) {

                // 0: top left, 1: top right, 2: bottom left, 3: bottom right
                var right = (corner & 1) === 0 ? 0 : width;
                var bottom = (corner & 2) === 0 ? 0 : height;
                var offset = (i * 4 + corner) * 3;
                positions[offset] = origin[0] + across[0] * right + down[0] * bottom;
                positions[offset + 1] = origin[1] + across[1] * right + down[1] * bottom;
                positions[offset + 2] = origin[2] + across[2] * right + down[2] * bottom;
            }

            // The atlas is addressed in pixels from its top left corner while
            // texture coordinates run from the bottom left corner
            var u0 = image.uv[0] / page.w;
            var u1 = (image.uv[0] + image.uv[2]) / page.w;
            var v0 = 1 - image.uv[1] / page.h;
            var v1 = 1 - (image.uv[1] + image.uv[3]) / page.h;
            var uv = i * 4 * 2;
            uvs[uv] = u0; uvs[uv + 1] = v0;
            uvs[uv + 2] = u1; uvs[uv + 3] = v0;
            uvs[uv + 4] = u0; uvs[uv + 5] = v1;
            uvs[uv + 6] = u1; uvs[uv + 7] = v1;

            // Wound counter clockwise as seen from the side the image faces
            var vertex = i * 4, element = i * 6;
            indices[element] = vertex;
            indices[element + 1] = vertex + 2;
            indices[element + 2] = vertex + 3;
            indices[element + 3] = vertex;
            indices[element + 4] = vertex + 3;
            indices[element + 5] = vertex + 1;
        }

        var geometry = new THREE.BufferGeometry();
        geometry.setAttribute("position", new THREE.BufferAttribute(positions, 3));
        geometry.setAttribute("uv", new THREE.BufferAttribute(uvs, 2));
        geometry.setIndex(new THREE.BufferAttribute(indices, 1));
        geometry.computeBoundingSphere();

        var mesh = new THREE.Mesh(geometry, new THREE.MeshBasicMaterial({
            map: map,
            side: THREE.FrontSide,
            // The map colors are either fully opaque or fully transparent, so
            // the transparent pixels can be discarded rather than blended;
            // that keeps the images writing depth and out of the sorted pass
            transparent: false,
            alphaTest: 0.5
        }));
        // Purely decorative, so let clicks pass straight through to the map
        mesh.raycast = function () {
        };

        return mesh;
    }

    function loadCell(cell, key) {

        // Captured so that a response arriving after the map changed can never
        // be applied, and never builds a URL that mixes the new world with the
        // previous one's cell and page names
        var directory = worldDirectory;
        var token = generation;
        var base = ASSETS + directory + "/";
        var entry = { group: new THREE.Group(), disposed: false };

        cells.set(key, entry);
        json(base + cell.f + ".json").then(function (data) {

            if (entry.disposed || token !== generation) {
                return;
            }

            return Promise.all(data.pages.map(function (page, i) {
                return texture(base + page.f).then(function (map) {

                    if (entry.disposed || token !== generation) {
                        map.dispose();
                        return;
                    }

                    var images = data.images.filter(function (image) {
                        return image.p === i;
                    });

                    if (images.length) {
                        entry.group.add(build(images, page, map));
                    }
                });
            }));
        }).then(function () {

            if (entry.disposed || token !== generation) {
                dispose(entry.group);
                return;
            }

            root.add(entry.group);
            bluemap.mapViewer.redraw();
        }).catch(function (e) {

            console.warn("[Images] failed to load " + key, e);
            // Remembered so that a cell which cannot be loaded is not asked
            // for again on every camera movement
            failures.set(key, Date.now() + RETRY_INTERVAL);
            if (cells.get(key) === entry) {
                unload(key);
            } else {
                dispose(entry.group);
            }
        });
    }

    function dispose(group) {
        group.traverse(function (object) {

            if (object.isMesh) {

                object.geometry.dispose();
                if (object.material.map) {
                    object.material.map.dispose();
                }

                object.material.dispose();
            }
        });
    }

    function unload(key) {

        var entry = cells.get(key);
        if (!entry) {
            return;
        }

        cells.delete(key);
        entry.disposed = true;
        root.remove(entry.group);
        dispose(entry.group);
    }

    function unloadAll() {

        Array.from(cells.keys()).forEach(unload);
        if (bluemap) {
            bluemap.mapViewer.redraw();
        }
    }

    /**
     * Load the cells that are within the view distance of the camera and
     * unload the ones that are not, keeping the number of atlases that are
     * held on the GPU within the configured budget.
     */
    function update() {

        updateScheduled = false;
        if (!world || !root) {
            return;
        }

        // What the viewer is looking at, not where the camera is. In the flat
        // map view the camera sits directly above the target at the zoom
        // distance, so its altitude alone exceeds the view distance at any
        // ordinary zoom and every cell would read as far away.
        var controls = bluemap.mapViewer.controlsManager;
        var position = controls && controls.position
            ? controls.position : bluemap.mapViewer.camera.position;
        var visible = [];
        for (var i = 0; i < world.cells.length; i++) {

            var cell = world.cells[i];
            var distance = distanceToBounds(position, cell.b);
            if (distance <= index.viewDistance) {
                visible.push({ cell: cell, distance: distance });
            }
        }

        visible.sort(function (first, second) {
            return first.distance - second.distance;
        });

        var wanted = new Set();
        var pages = 0;
        var now = Date.now();
        for (var j = 0; j < visible.length; j++) {

            var cellData = visible[j].cell;
            var key = worldDirectory + "/" + cellData.f;
            // Charged the number of atlases the cell actually has, loaded or
            // not, so that a cell cannot be admitted while it is loading only
            // to be evicted again the moment its real size is known
            pages += cellData.p || 1;
            if (pages > index.maxLoadedPages && wanted.size > 0) {
                break;
            }

            wanted.add(key);
            var failure = failures.get(key);
            if (failure !== undefined && failure <= now) {
                failures.delete(key);
                failure = undefined;
            }

            if (!cells.has(key) && failure === undefined) {
                loadCell(cellData, key);
            }
        }

        var changed = false;
        Array.from(cells.keys()).forEach(function (key) {

            if (!wanted.has(key)) {
                unload(key);
                changed = true;
            }
        });

        if (changed) {
            bluemap.mapViewer.redraw();
        }
    }

    function scheduleUpdate() {

        if (!updateScheduled) {
            updateScheduled = true;
            setTimeout(update, UPDATE_INTERVAL);
        }
    }

    /**
     * Switch to the images of the map that is currently being viewed, retrying
     * if they cannot be fetched.
     */
    function switchMap() {

        var map = bluemap.mapViewer.map;
        var directory = map && index ? index.worlds[map.data.id] : null;
        if (directory === worldDirectory && (world || worldLoading)) {
            return;
        }

        if (directory !== worldDirectory) {

            generation++;
            worldDirectory = directory;
            world = null;
            unloadAll();
        }

        if (!directory) {
            return;
        }

        var token = ++generation;
        worldLoading = true;
        json(ASSETS + directory + "/index.json?v=" + index.v).then(function (data) {

            worldLoading = false;
            if (token === generation) {
                world = data;
                update();
            }
        }).catch(function (e) {

            worldLoading = false;
            console.warn("[Images] failed to load the image index of " + directory, e);
            if (token === generation) {
                setTimeout(switchMap, RETRY_INTERVAL);
            }
        });
    }

    /**
     * Pick up images that were added, changed or removed on the server
     * without needing the page to be reloaded.
     */
    function poll() {
        json(ASSETS + "index.json?t=" + Date.now()).then(function (data) {

            if (index && data.v === index.v) {
                return;
            }

            index = data;
            generation++;
            worldDirectory = null;
            world = null;
            worldLoading = false;
            failures.clear();
            unloadAll();
            switchMap();
        }).catch(function () {
            // BlueMap is reloading, or the web root is briefly unreadable;
            // the next poll will pick the assets up
        });
    }

    /**
     * Attach to the web app and start watching for images.
     *
     * <p>The index is fetched separately from everything else and simply
     * retried: the server has not necessarily exported anything by the time
     * the first person opens the map, and a page that gave up on that first
     * fetch would show no images at all until it was reloaded by hand.
     */
    function init(app) {

        if (started) {
            return Promise.resolve();
        }

        started = true;
        bluemap = app;
        THREE = window.BlueMap.Three;
        root = new THREE.Group();
        bluemap.mapViewer.markers.add(root);
        bluemap.events.addEventListener("bluemapMapChanged", switchMap);
        bluemap.events.addEventListener("bluemapCameraMoved", scheduleUpdate);
        setInterval(poll, RELOAD_INTERVAL);
        loadIndex();
        return Promise.resolve();
    }

    function loadIndex() {
        json(ASSETS + "index.json?t=" + Date.now()).then(function (data) {

            index = data;
            switchMap();
        }).catch(function (e) {

            console.warn("[Images] waiting for the image index", e);
            setTimeout(loadIndex, RETRY_INTERVAL);
        });
    }

    waitFor(function () {

        var app = window.bluemap;
        return app && app.mapViewer && app.mapViewer.markers &&
            window.BlueMap && window.BlueMap.Three ? app : null;
    }, 60000).then(init).catch(function (e) {
        console.warn("[Images] not rendering images on the map", e);
    });
})();
