package io.github.datagenplorix.commonbase.engine.driver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

/**
 * Builds throw-away JDBC driver jars at test time with the JDK compiler and
 * {@link JarOutputStream}. No compiled driver stub or binary is committed to
 * the repository.
 */
final class ExternalDriverTestJars {

    private static final String SUPPORT_CLASS = "stub.StubJdbcSupport";

    private ExternalDriverTestJars() {
    }

    static Path hiveJar(Path directory, String jarName) throws Exception {
        return driverJar(directory, jarName, "org.apache.hive.jdbc.HiveDriver", "jdbc:hive2://", 9, 2, false);
    }

    static Path impalaJar(Path directory, String jarName) throws Exception {
        return driverJar(
                directory, jarName, "com.cloudera.impala.jdbc.Driver", "jdbc:impala://", 6, 1, false);
    }

    static Path impalaLegacyJar(Path directory, String jarName) throws Exception {
        return driverJar(
                directory, jarName, "com.cloudera.impala.jdbc41.Driver", "jdbc:impala://", 5, 0, false);
    }

    static Path nonAllowlistedJar(Path directory, String jarName) throws Exception {
        // Even with a JDBC service file, a class outside the hard-coded
        // allow-list must never be loaded or registered by the loader.
        return driverJar(directory, jarName, "com.evil.Driver", "jdbc:hive2://", 1, 0, true);
    }

    static Path wrongTypeHiveJar(Path directory, String jarName) throws Exception {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("org/apache/hive/jdbc/HiveDriver.java",
                "package org.apache.hive.jdbc;\n\npublic class HiveDriver {\n}\n");
        return buildJar(directory, jarName, sources, Map.of());
    }

    private static Path driverJar(
            Path directory,
            String jarName,
            String className,
            String urlPrefix,
            int majorVersion,
            int minorVersion,
            boolean serviceFile) throws Exception {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put(classPath(SUPPORT_CLASS), supportSource());
        sources.put(classPath(className), driverSource(className, urlPrefix, majorVersion, minorVersion));
        Map<String, String> resources = new LinkedHashMap<>();
        if (serviceFile) {
            resources.put("META-INF/services/java.sql.Driver", className + "\n");
        }
        return buildJar(directory, jarName, sources, resources);
    }

    private static String classPath(String className) {
        return className.replace('.', '/') + ".java";
    }

    private static String driverSource(String className, String urlPrefix, int majorVersion, int minorVersion) {
        int dot = className.lastIndexOf('.');
        String packageName = dot < 0 ? "" : className.substring(0, dot);
        String simpleName = dot < 0 ? className : className.substring(dot + 1);
        StringBuilder source = new StringBuilder();
        if (!packageName.isEmpty()) {
            source.append("package ").append(packageName).append(";\n\n");
        }
        source.append("import java.sql.Connection;\n")
                .append("import java.sql.DriverPropertyInfo;\n")
                .append("import java.sql.SQLException;\n")
                .append("import java.util.Properties;\n")
                .append("import java.util.logging.Logger;\n")
                .append("import stub.StubJdbcSupport;\n\n")
                .append("public class ").append(simpleName).append(" implements java.sql.Driver {\n")
                .append("    @Override\n")
                .append("    public Connection connect(String url, Properties info) throws SQLException {\n")
                .append("        if (!acceptsURL(url)) {\n")
                .append("            return null;\n")
                .append("        }\n")
                .append("        return StubJdbcSupport.connection();\n")
                .append("    }\n\n")
                .append("    @Override\n")
                .append("    public boolean acceptsURL(String url) {\n")
                .append("        return url != null && url.startsWith(\"")
                .append(urlPrefix)
                .append("\");\n")
                .append("    }\n\n")
                .append("    @Override\n")
                .append("    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) {\n")
                .append("        return new DriverPropertyInfo[0];\n")
                .append("    }\n\n")
                .append("    @Override\n")
                .append("    public int getMajorVersion() {\n")
                .append("        return ").append(majorVersion).append(";\n")
                .append("    }\n\n")
                .append("    @Override\n")
                .append("    public int getMinorVersion() {\n")
                .append("        return ").append(minorVersion).append(";\n")
                .append("    }\n\n")
                .append("    @Override\n")
                .append("    public boolean jdbcCompliant() {\n")
                .append("        return false;\n")
                .append("    }\n\n")
                .append("    @Override\n")
                .append("    public Logger getParentLogger() {\n")
                .append("        return Logger.getGlobal();\n")
                .append("    }\n")
                .append("}\n");
        return source.toString();
    }

    private static String supportSource() {
        return """
                package stub;

                import java.lang.reflect.InvocationHandler;
                import java.lang.reflect.Method;
                import java.lang.reflect.Proxy;
                import java.sql.Connection;
                import java.sql.DatabaseMetaData;
                import java.sql.PreparedStatement;
                import java.sql.ResultSet;
                import java.sql.ResultSetMetaData;
                import java.sql.SQLException;
                import java.sql.Types;
                import java.util.List;
                import java.util.concurrent.atomic.AtomicInteger;

                public final class StubJdbcSupport {
                    private StubJdbcSupport() {
                    }

                    public static Connection connection() {
                        return proxy(Connection.class, (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "setReadOnly":
                                case "close":
                                    return null;
                                case "isClosed":
                                    return false;
                                case "getAutoCommit":
                                    return true;
                                case "prepareStatement":
                                    return preparedStatement();
                                case "getMetaData":
                                    return databaseMetaData();
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
                    }

                    private static PreparedStatement preparedStatement() {
                        return proxy(PreparedStatement.class, (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "executeQuery":
                                    return resultSet(List.of("id", "name"), List.of(
                                            new Object[] {1, "alpha"},
                                            new Object[] {2, "beta"}));
                                case "close":
                                case "cancel":
                                case "setFetchDirection":
                                case "setFetchSize":
                                case "setQueryTimeout":
                                case "setObject":
                                case "setMaxRows":
                                    return null;
                                case "getFetchSize":
                                    return 50;
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
                    }

                    private static ResultSet resultSet(List<String> columns, List<Object[]> rows) {
                        AtomicInteger index = new AtomicInteger(-1);
                        ResultSetMetaData metaData = resultSetMetaData(columns);
                        return proxy(ResultSet.class, (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "next":
                                    return index.incrementAndGet() < rows.size();
                                case "getObject":
                                    return value(columns, rows, index.get(), args[0]);
                                case "getString": {
                                    Object value = value(columns, rows, index.get(), args[0]);
                                    return value == null ? null : String.valueOf(value);
                                }
                                case "getInt": {
                                    Object value = value(columns, rows, index.get(), args[0]);
                                    return value == null ? 0 : ((Number) value).intValue();
                                }
                                case "getMetaData":
                                    return metaData;
                                case "close":
                                    return null;
                                case "isClosed":
                                    return false;
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
                    }

                    private static Object value(
                            List<String> columns, List<Object[]> rows, int row, Object key) throws SQLException {
                        if (row < 0 || row >= rows.size()) {
                            throw new SQLException("no current row");
                        }
                        int column = key instanceof Number number
                                ? number.intValue() - 1
                                : columns.indexOf(String.valueOf(key));
                        Object[] values = rows.get(row);
                        return column < 0 || column >= values.length ? null : values[column];
                    }

                    private static ResultSetMetaData resultSetMetaData(List<String> columns) {
                        return proxy(ResultSetMetaData.class, (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getColumnCount":
                                    return columns.size();
                                case "getColumnLabel":
                                case "getColumnName":
                                    return columns.get(((Number) args[0]).intValue() - 1);
                                case "getColumnTypeName":
                                    return "name".equals(columns.get(((Number) args[0]).intValue() - 1))
                                            ? "STRING" : "INTEGER";
                                case "getColumnType":
                                    return "name".equals(columns.get(((Number) args[0]).intValue() - 1))
                                            ? Types.VARCHAR : Types.INTEGER;
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
                    }

                    private static DatabaseMetaData databaseMetaData() {
                        return proxy(DatabaseMetaData.class, (proxy, method, args) -> {
                            switch (method.getName()) {
                                case "getSearchStringEscape":
                                    return String.valueOf((char) 92);
                                case "getTables":
                                    return resultSet(
                                            List.of("TABLE_NAME", "TABLE_TYPE", "REMARKS"),
                                            List.of(
                                                    new Object[] {"orders", "TABLE", "orders table"},
                                                    new Object[] {"orders_view", "VIEW", "orders view"}));
                                case "getColumns":
                                    return resultSet(
                                            List.of("COLUMN_NAME", "TYPE_NAME", "DATA_TYPE", "COLUMN_SIZE",
                                                    "DECIMAL_DIGITS", "NULLABLE", "COLUMN_DEF", "REMARKS",
                                                    "ORDINAL_POSITION"),
                                            List.of(
                                                    new Object[] {"order_id", "int", 4, 0, 0, 0, null, "order id", 1},
                                                    new Object[] {"customer_id", "bigint", -5, 0, 0, 1, null,
                                                            "customer id", 2}));
                                case "getDatabaseProductName":
                                    return "stub-jdbc";
                                default:
                                    return defaultValue(method.getReturnType());
                            }
                        });
                    }

                    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
                        InvocationHandler safe = (proxy, method, args) -> {
                            if (method.getDeclaringClass() == Object.class) {
                                switch (method.getName()) {
                                    case "toString":
                                        return "stub-" + type.getSimpleName();
                                    case "hashCode":
                                        return System.identityHashCode(proxy);
                                    case "equals":
                                        return proxy == args[0];
                                    default:
                                        return null;
                                }
                            }
                            return handler.invoke(proxy, method, args);
                        };
                        @SuppressWarnings("unchecked")
                        T result = (T) Proxy.newProxyInstance(
                                StubJdbcSupport.class.getClassLoader(), new Class<?>[] {type}, safe);
                        return result;
                    }

                    private static Object defaultValue(Class<?> type) {
                        if (!type.isPrimitive()) {
                            return null;
                        }
                        if (type == boolean.class) {
                            return false;
                        }
                        if (type == int.class) {
                            return 0;
                        }
                        if (type == long.class) {
                            return 0L;
                        }
                        if (type == short.class) {
                            return (short) 0;
                        }
                        if (type == byte.class) {
                            return (byte) 0;
                        }
                        if (type == char.class) {
                            return (char) 0;
                        }
                        if (type == float.class) {
                            return 0f;
                        }
                        if (type == double.class) {
                            return 0d;
                        }
                        return null;
                    }
                }
                """;
    }

    private static Path buildJar(
            Path directory,
            String jarName,
            Map<String, String> sources,
            Map<String, String> resources) throws Exception {
        Files.createDirectories(directory);
        Path build = Files.createTempDirectory(directory, ".stub-build-");
        try {
            Path sourceDirectory = Files.createDirectories(build.resolve("src"));
            Path classesDirectory = Files.createDirectories(build.resolve("classes"));
            List<String> sourceFiles = new ArrayList<>();
            for (Map.Entry<String, String> entry : sources.entrySet()) {
                Path file = sourceDirectory.resolve(entry.getKey());
                Files.createDirectories(file.getParent());
                Files.writeString(file, entry.getValue(), StandardCharsets.UTF_8);
                sourceFiles.add(file.toString());
            }
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            if (compiler == null) {
                throw new IllegalStateException("a JDK is required to compile stub JDBC drivers");
            }
            List<String> arguments = new ArrayList<>();
            arguments.add("-d");
            arguments.add(classesDirectory.toString());
            arguments.addAll(sourceFiles);
            int exitCode = compiler.run(null, null, null, arguments.toArray(String[]::new));
            if (exitCode != 0) {
                throw new IllegalStateException("stub JDBC driver compilation failed with exit code " + exitCode);
            }
            Path target = directory.resolve(jarName);
            try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(target))) {
                try (Stream<Path> walk = Files.walk(classesDirectory)) {
                    for (Path classFile : walk.filter(Files::isRegularFile).sorted().toList()) {
                        String entryName = classesDirectory.relativize(classFile).toString().replace('\\', '/');
                        output.putNextEntry(new JarEntry(entryName));
                        output.write(Files.readAllBytes(classFile));
                        output.closeEntry();
                    }
                }
                for (Map.Entry<String, String> resource : resources.entrySet()) {
                    output.putNextEntry(new JarEntry(resource.getKey()));
                    output.write(resource.getValue().getBytes(StandardCharsets.UTF_8));
                    output.closeEntry();
                }
            }
            return target;
        } finally {
            try (Stream<Path> walk = Files.walk(build)) {
                for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // Best-effort cleanup of the temporary compilation directory.
                    }
                }
            }
        }
    }
}
