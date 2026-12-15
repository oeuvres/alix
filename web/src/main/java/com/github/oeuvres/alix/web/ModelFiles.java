package com.github.oeuvres.alix.web;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Discovers the vector models of a corpus in {@code modelsRoot/corpus/}.
 * Only immediate, regular {@code *.bin} files are selectable. The default
 * model is {@code default.bin}, or its target when it is a symbolic link
 * to another selectable model; otherwise the first filename in natural
 * alphabetical order is the default. No model is loaded during discovery.
 * The directory is scanned on each call so changes require no restart.
 */
public final class ModelFiles
{
    /**
     * Utility class; not instantiated.
     */
    private ModelFiles() {}

    /**
     * Lists the selectable models of one corpus, with the default first.
     * A symbolic {@code default.bin} is represented by its target filename,
     * without a duplicate entry. Other symbolic links are not selectable.
     * The corpus directory itself must not be a symbolic link.
     *
     * @param root configured models root, or null if models are disabled
     * @param corpus name of the corpus (one directory component)
     * @return ordered, immutable list of absolute model paths; empty if absent
     * @throws IOException if the directory cannot be read
     */
    public static List<Path> list(final Path root, final String corpus) throws IOException
    {
        if (root == null || corpus == null || corpus.isBlank()
            || corpus.equals(".") || corpus.equals("..")
            || corpus.indexOf('/') >= 0 || corpus.indexOf('\\') >= 0) {
            return List.of();
        }
        final Path name;
        try {
            name = root.getFileSystem().getPath(corpus);
        }
        catch (InvalidPathException e) {
            return List.of();
        }
        if (name.getRoot() != null || name.getNameCount() != 1) return List.of();
        final Path directory = root.toAbsolutePath().normalize().resolve(name);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        final List<Path> models = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            files.filter(path -> path.getFileName().toString().endsWith(".bin"))
                .filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
                .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                .forEach(models::add);
        }
        catch (UncheckedIOException e) {
            throw e.getCause();
        }
        final Path preferred = directory.resolve("default.bin");
        Path first = preferred;
        if (Files.isSymbolicLink(preferred)) {
            try {
                // Accept only a target already present in the corpus model list.
                first = preferred.toRealPath();
                final Path realDirectory = directory.toRealPath();
                first = realDirectory.equals(first.getParent())
                    ? directory.resolve(first.getFileName()) : null;
            }
            catch (IOException e) {
                // A dangling or unreadable default link does not hide other models.
                first = null;
            }
        }
        if (first != null && models.remove(first)) {
            models.add(0, first);
        }
        return List.copyOf(models);
    }
}
