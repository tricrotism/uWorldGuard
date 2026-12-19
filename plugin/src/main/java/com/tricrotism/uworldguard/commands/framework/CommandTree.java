package com.tricrotism.uworldguard.commands.framework;

import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Annotated command methods turned into one Brigadier tree and registered through Paper's command
 * lifecycle event. It covers what uWorldGuard's commands use and no more: literals with aliases,
 * word, whole number, true/false and greedy arguments, optional trailing arguments, value and
 * presence flags after the arguments, a permission per command, and named suggestion providers.
 *
 * <p>Brigadier parses the line on the server too. Argument types and permissions decide whether a
 * line runs and which command it reaches, and a malformed number, true/false value or word is
 * refused there with the server's own message. The command that runs then reads the typed line
 * again against its own route, so a flag typed where an optional argument could go binds as the
 * flag whichever path Brigadier took through the tree.
 *
 * <p>Mistakes in the annotations, such as an argument missing from its route or two commands ending
 * at the same place, throw from {@link #of} so they surface when the plugin enables.
 */
@NullMarked
public final class CommandTree {

    private static final String FLAGS_NODE = "flags";

    private final Logger logger;
    private final String label;
    private final List<String> aliases;
    private final @Nullable String description;
    private final List<Route> routes;
    private final Node root;
    /**
     * Arguments whose tab completion already logged a failure, so it logs once and not per keystroke.
     */
    private final Set<String> failedSuggestions = ConcurrentHashMap.newKeySet();

    private CommandTree(
        final Logger logger, final String label, final List<String> aliases, final @Nullable String description,
        final List<Route> routes, final Node root
    ) {
        this.logger = logger;
        this.label = label;
        this.aliases = aliases;
        this.description = description;
        this.routes = routes;
        this.root = root;
    }

    /**
     * Reads every {@link Command} and {@link Suggestions} method of {@code handlers}. All routes share
     * one root, the first word of every {@link Command}. {@code logger} reports tab completions that
     * throw, which are answered with whatever was gathered instead.
     *
     * @throws IllegalStateException when the annotations do not describe a usable tree
     */
    public static CommandTree of(final Logger logger, final Object... handlers) {
        final Map<String, Suggester> suggesters = new HashMap<>();
        for (final Object handler : handlers) {
            for (final Method method : handler.getClass().getMethods()) {
                final Suggestions named = method.getAnnotation(Suggestions.class);
                if (named == null) continue;
                final Class<?>[] types = method.getParameterTypes();
                if (types.length != 2 || types[0] != SuggestionContext.class || types[1] != String.class
                    || !List.class.isAssignableFrom(method.getReturnType())) {
                    throw new IllegalStateException(where(method)
                        + " has to take (SuggestionContext, String) and return List<String>");
                }
                method.setAccessible(true);
                if (suggesters.putIfAbsent(named.value(), new Suggester(handler, method)) != null) {
                    throw new IllegalStateException("Two suggestion providers are named " + named.value());
                }
            }
        }

        String rootWord = null;
        final List<Route> routes = new ArrayList<>();
        for (final Object handler : handlers) {
            for (final Method method : handler.getClass().getMethods()) {
                final Command[] commands = method.getAnnotationsByType(Command.class);
                if (commands.length == 0) continue;
                final Target target = target(handler, method, suggesters);
                for (final Command command : commands) {
                    final String[] words = command.value().trim().split(" +");
                    if (rootWord == null) {
                        rootWord = words[0];
                    } else if (!rootWord.equals(words[0])) {
                        throw new IllegalStateException(where(method) + " starts with " + words[0]
                            + " where the other commands start with " + rootWord);
                    }
                    routes.add(route(target, words, method));
                }
            }
        }
        if (rootWord == null) {
            throw new IllegalStateException("No @Command methods");
        }

        final Node root = new Node("", null, null);
        for (final Route route : routes) {
            insert(root, route, 0);
        }
        checkAmbiguity(root);

        final List<String> names = List.of(rootWord.split("\\|"));
        final Route bare = root.executes;
        return new CommandTree(logger, names.getFirst(), names.subList(1, names.size()),
            bare == null || bare.target().description().isEmpty() ? null : bare.target().description(),
            List.copyOf(routes), root);
    }

    /**
     * Registers the tree under its root label and aliases, from a {@code LifecycleEvents.COMMANDS}
     * handler.
     */
    public void register(final Commands registrar) {
        registrar.register(node(label), description, aliases);
    }

    /**
     * A new tree under {@code rootLabel}. Each registration needs new nodes, since Paper reuses its
     * converted copy of any node it has seen before. Tests add one to a dispatcher of their own.
     */
    public LiteralCommandNode<CommandSourceStack> node(final String rootLabel) {
        final LiteralArgumentBuilder<CommandSourceStack> builder = LiteralArgumentBuilder.literal(rootLabel);
        builder.requires(requirement(root.routes));
        final Route bare = root.executes;
        if (bare != null) {
            builder.executes(context -> run(bare, 0, context));
        }
        addChildren(builder, root, 1);
        return builder.build();
    }

    /**
     * One entry per {@link Command} route, in the order they were read, for a command list. The
     * route without arguments, the bare root, has an empty name and syntax.
     */
    public List<Entry> commands() {
        final List<Entry> entries = new ArrayList<>(routes.size());
        for (final Route route : routes) {
            final List<Part> parts = route.parts();
            final String name = parts.isEmpty() || !(parts.getFirst() instanceof Literal first)
                ? "" : first.names().getFirst();
            entries.add(new Entry(name, syntax(route), route.target().description(), route.target().permission()));
        }
        return entries;
    }

    /**
     * A command as the command list shows it.
     *
     * @param name        the first word after the root, or empty for the bare root
     * @param syntax      everything after the root: literals by their first name, {@code <required>}
     *                    and {@code [optional]} arguments, then the flags as
     *                    {@code [--group [group] | --world [world]]}
     * @param description the {@link CommandDescription}, or empty
     * @param permission  the {@link Permission}, or {@code null} when anyone may run it
     */
    public record Entry(String name, String syntax, String description, @Nullable String permission) {

        public boolean permitted(final CommandSender sender) {
            return permission == null || sender.hasPermission(permission);
        }
    }

    private enum Kind {WORD, INTEGER, BOOLEAN, GREEDY, YIELDING, FLAGS}

    private sealed interface Part permits Literal, Arg {}

    private record Literal(List<String> names) implements Part {}

    private record Arg(String name, Kind kind, boolean optional, @Nullable Suggester suggester) implements Part {}

    private record ArgSpec(Kind kind, @Nullable Suggester suggester, boolean primitive) {}

    private record Flag(String name, List<String> aliases, boolean presence, @Nullable Suggester suggester) {

        boolean spelledAs(final String word) {
            return word.startsWith("--") ? word.substring(2).equals(name)
                : word.startsWith("-") && aliases.contains(word.substring(1));
        }

        List<String> spellings() {
            final List<String> spellings = new ArrayList<>(aliases.size() + 1);
            spellings.add("--" + name);
            for (final String alias : aliases) {
                spellings.add("-" + alias);
            }
            return spellings;
        }
    }

    /**
     * Where a parameter's value comes from: an argument by name, or a flag as {@code --name}.
     */
    private record Binding(String key, Class<?> type) {}

    private record Target(
        Object handler, Method method, @Nullable String permission, String description,
        Map<String, ArgSpec> arguments, List<Flag> flags, List<Binding> bindings
    ) {}

    private record Route(Target target, List<Part> parts) {

        @Nullable Flag flag(final String word) {
            for (final Flag flag : target.flags()) {
                if (flag.spelledAs(word)) return flag;
            }
            return null;
        }
    }

    /**
     * Adds one node's suggestions to a builder that starts where the node starts.
     */
    @FunctionalInterface
    private interface Suggest {
        void into(CommandContext<CommandSourceStack> context, SuggestionsBuilder builder);
    }

    private record Suggester(Object handler, Method method) {

        @SuppressWarnings("unchecked")
        List<String> suggest(final SuggestionContext context, final String typed) {
            try {
                return (List<String>) method.invoke(handler, context, typed);
            } catch (final IllegalAccessException e) {
                throw new IllegalStateException(e);
            } catch (final InvocationTargetException e) {
                throw unwrap(e);
            }
        }
    }

    /**
     * A node of the tree before it becomes Brigadier's, while routes are still being merged into it.
     * {@code kind} is {@code null} for a literal.
     */
    private static final class Node {

        final String name;
        final @Nullable Kind kind;
        final @Nullable Suggester suggester;
        final Map<String, Node> children = new LinkedHashMap<>();
        final Set<Route> routes = Collections.newSetFromMap(new IdentityHashMap<>());
        @Nullable Route executes;

        Node(final String name, final @Nullable Kind kind, final @Nullable Suggester suggester) {
            this.name = name;
            this.kind = kind;
            this.suggester = suggester;
        }

        Route route() {
            return routes.iterator().next();
        }
    }

    private static Target target(final Object handler, final Method method, final Map<String, Suggester> suggesters) {
        final Parameter[] parameters = method.getParameters();
        if (parameters.length == 0 || parameters[0].getType() != CommandSender.class) {
            throw new IllegalStateException(where(method) + " has to take the CommandSender first");
        }
        final Map<String, ArgSpec> arguments = new LinkedHashMap<>();
        final List<Flag> flags = new ArrayList<>();
        final Set<String> spellings = new HashSet<>();
        final List<Binding> bindings = new ArrayList<>(parameters.length - 1);
        for (int i = 1; i < parameters.length; i++) {
            final Parameter parameter = parameters[i];
            final Class<?> type = parameter.getType();
            final Argument argument = parameter.getAnnotation(Argument.class);
            final CommandFlag flag = parameter.getAnnotation(CommandFlag.class);
            if ((argument == null) == (flag == null)) {
                throw new IllegalStateException(where(method) + " parameter " + i
                    + " needs exactly one of @Argument or @CommandFlag");
            }
            if (argument != null) {
                final ArgSpec spec = new ArgSpec(kind(method, parameter, type),
                    suggester(method, argument.suggestions(), suggesters), type.isPrimitive());
                if (arguments.putIfAbsent(argument.value(), spec) != null) {
                    throw new IllegalStateException(where(method) + " binds " + argument.value() + " twice");
                }
                bindings.add(new Binding(argument.value(), type));
                continue;
            }
            final boolean presence = type == boolean.class;
            if (!presence && type != String.class) {
                throw new IllegalStateException(where(method) + " flag " + flag.value()
                    + " has to be a String or a boolean");
            }
            final Flag added = new Flag(flag.value(), List.of(flag.aliases()), presence,
                presence ? null : suggester(method, flag.suggestions(), suggesters));
            for (final String spelling : added.spellings()) {
                if (!spellings.add(spelling)) {
                    throw new IllegalStateException(where(method) + " spells two flags " + spelling);
                }
            }
            flags.add(added);
            bindings.add(new Binding("--" + flag.value(), type));
        }
        final Permission permission = method.getAnnotation(Permission.class);
        final CommandDescription description = method.getAnnotation(CommandDescription.class);
        method.setAccessible(true);
        return new Target(handler, method, permission == null ? null : permission.value(),
            description == null ? "" : description.value(), arguments, List.copyOf(flags), List.copyOf(bindings));
    }

    private static Kind kind(final Method method, final Parameter parameter, final Class<?> type) {
        final boolean yielding = parameter.isAnnotationPresent(FlagYielding.class);
        if (yielding || parameter.isAnnotationPresent(Greedy.class)) {
            if (type != String.class) {
                throw new IllegalStateException(where(method) + " has a greedy argument that is not a String");
            }
            return yielding ? Kind.YIELDING : Kind.GREEDY;
        }
        if (type == String.class) return Kind.WORD;
        if (type == int.class || type == Integer.class) return Kind.INTEGER;
        if (type == boolean.class || type == Boolean.class) return Kind.BOOLEAN;
        throw new IllegalStateException(where(method) + " has an argument of unsupported type " + type.getName());
    }

    private static @Nullable Suggester suggester(
        final Method method, final String name, final Map<String, Suggester> suggesters
    ) {
        if (name.isEmpty()) return null;
        final Suggester suggester = suggesters.get(name);
        if (suggester == null) {
            throw new IllegalStateException(where(method) + " refers to missing suggestions " + name);
        }
        return suggester;
    }

    private static Route route(final Target target, final String[] words, final Method method) {
        final List<Part> parts = new ArrayList<>(words.length - 1);
        final Set<String> named = new HashSet<>();
        boolean optionalSeen = false;
        for (int i = 1; i < words.length; i++) {
            final String word = words[i];
            final boolean required = word.startsWith("<") && word.endsWith(">");
            final boolean optional = word.startsWith("[") && word.endsWith("]");
            if (!required && !optional) {
                if (optionalSeen) {
                    throw new IllegalStateException(where(method) + " has " + word + " after an optional argument");
                }
                parts.add(new Literal(List.of(word.split("\\|"))));
                continue;
            }
            final String name = word.substring(1, word.length() - 1);
            final ArgSpec spec = target.arguments().get(name);
            if (spec == null) {
                throw new IllegalStateException(where(method) + " has no @Argument(\"" + name + "\") parameter");
            }
            if (!named.add(name)) {
                throw new IllegalStateException(where(method) + " names " + name + " twice");
            }
            if (required && optionalSeen) {
                throw new IllegalStateException(where(method) + " has <" + name + "> after an optional argument");
            }
            if ((spec.kind() == Kind.GREEDY || spec.kind() == Kind.YIELDING) && i != words.length - 1) {
                throw new IllegalStateException(where(method) + " has a greedy " + name + " before the end");
            }
            if (spec.kind() == Kind.GREEDY && !target.flags().isEmpty()) {
                throw new IllegalStateException(where(method) + " has flags, which a @Greedy " + name
                    + " would swallow. Use @FlagYielding");
            }
            if (optional && spec.primitive()) {
                throw new IllegalStateException(where(method) + " has an optional " + name
                    + " on a primitive, which cannot be left out");
            }
            optionalSeen |= optional;
            parts.add(new Arg(name, spec.kind(), optional, spec.suggester()));
        }
        if (!named.equals(target.arguments().keySet())) {
            throw new IllegalStateException(where(method) + " binds arguments its route " + String.join(" ", words)
                + " does not name");
        }
        return new Route(target, List.copyOf(parts));
    }

    private static void insert(final Node node, final Route route, final int index) {
        node.routes.add(route);
        final List<Part> parts = route.parts();
        if (index == parts.size()) {
            executable(node, route, index);
            return;
        }
        switch (parts.get(index)) {
            case Literal literal -> {
                for (final String name : literal.names()) {
                    insert(child(node, name, null, null), route, index + 1);
                }
            }
            case Arg arg -> {
                if (arg.optional()) {
                    executable(node, route, index);
                }
                insert(child(node, arg.name(), arg.kind(), arg.suggester()), route, index + 1);
            }
        }
    }

    /**
     * Marks where {@code route} can end. A route with flags also gets a trailing greedy node there to
     * type them in, unless the node is a flag-yielding argument, or comes right before one, which
     * already reads them.
     */
    private static void executable(final Node node, final Route route, final int index) {
        endsAt(node, route);
        if (route.target().flags().isEmpty() || node.kind == Kind.YIELDING) return;
        if (index < route.parts().size() && route.parts().get(index) instanceof Arg next && next.kind() == Kind.YIELDING) {
            return;
        }
        final Node flags = child(node, FLAGS_NODE, Kind.FLAGS, null);
        flags.routes.add(route);
        endsAt(flags, route);
    }

    private static void endsAt(final Node node, final Route route) {
        if (node.executes != null && node.executes != route) {
            throw new IllegalStateException("Two commands end at the same place: " + where(node.executes.target().method())
                + " and " + where(route.target().method()));
        }
        node.executes = route;
    }

    private static Node child(
        final Node parent, final String name, final @Nullable Kind kind, final @Nullable Suggester suggester
    ) {
        final Node existing = parent.children.get(name);
        if (existing == null) {
            final Node created = new Node(name, kind, suggester);
            parent.children.put(name, created);
            return created;
        }
        if (existing.kind != kind || !Objects.equals(existing.suggester, suggester)) {
            throw new IllegalStateException(name + " is two different arguments in the same place");
        }
        return existing;
    }

    /**
     * Brigadier tries every argument child of a node and keeps whichever parse reads furthest, so two
     * argument children are only safe when they belong to the same single command, which binds the
     * line itself either way.
     */
    private static void checkAmbiguity(final Node node) {
        final Set<Route> owners = Collections.newSetFromMap(new IdentityHashMap<>());
        int arguments = 0;
        for (final Node child : node.children.values()) {
            if (child.kind != null) {
                arguments++;
                owners.addAll(child.routes);
            }
            checkAmbiguity(child);
        }
        if (arguments > 1 && owners.size() > 1) {
            final List<String> methods = new ArrayList<>();
            for (final Route owner : owners) {
                methods.add(where(owner.target().method()));
            }
            throw new IllegalStateException("Ambiguous arguments after " + node.name + ": " + String.join(", ", methods));
        }
    }

    /**
     * {@code depth} counts the nodes from the first one below the root down to this one, which is how
     * a command finds where its line starts. {@code suggest} is what this node offers, as
     * {@link #addChildren} decided.
     */
    private ArgumentBuilder<CommandSourceStack, ?> build(final Node node, final int depth, final @Nullable Suggest suggest) {
        final ArgumentBuilder<CommandSourceStack, ?> builder;
        if (node.kind == null) {
            builder = LiteralArgumentBuilder.<CommandSourceStack>literal(node.name);
        } else {
            final RequiredArgumentBuilder<CommandSourceStack, ?> argument = argument(node.name, node.kind);
            if (suggest != null) {
                argument.suggests((context, suggestions) -> {
                    suggest.into(context, suggestions);
                    return suggestions.buildFuture();
                });
            }
            builder = argument;
        }
        builder.requires(requirement(node.routes));
        final Route route = node.executes;
        if (route != null) {
            builder.executes(context -> run(route, depth, context));
        }
        addChildren(builder, node, depth + 1);
        return builder;
    }

    /**
     * Gives at most one argument child of {@code node} suggestions of its own, carrying those of its
     * siblings too. The vanilla client asks the server once for every such child and cancels each
     * request when it sends the next, so two of them under one node leave the player with no
     * suggestions at all. The server asks every child, so one answer still covers them all.
     */
    private void addChildren(final ArgumentBuilder<CommandSourceStack, ?> builder, final Node node, final int depth) {
        Node holder = null;
        Suggest merged = null;
        for (final Node child : node.children.values()) {
            final Suggest raw = child.kind == null ? null : suggest(child);
            if (raw == null) continue;
            final Suggest own = contained(child.name, raw);
            if (merged == null) {
                holder = child;
                merged = own;
            } else {
                final Suggest before = merged;
                merged = (context, suggestions) -> {
                    before.into(context, suggestions);
                    own.into(context, suggestions);
                };
            }
        }
        for (final Node child : node.children.values()) {
            builder.then(build(child, depth, child == holder ? merged : null));
        }
    }

    /**
     * {@code suggest} made unable to throw. On Folia and Canvas the server completes a command inside
     * the player's region tick, where an exception from a provider stops the whole server, so a
     * failure is logged once and the player gets whatever the other suggestions gathered.
     */
    private Suggest contained(final String name, final Suggest suggest) {
        return (context, suggestions) -> {
            try {
                suggest.into(context, suggestions);
            } catch (final RuntimeException e) {
                if (failedSuggestions.add(name)) {
                    logger.log(Level.WARNING, "Tab completion for /" + label + " failed at <" + name
                        + ">. Further failures there are not logged.", e);
                }
            }
        };
    }

    private static RequiredArgumentBuilder<CommandSourceStack, ?> argument(final String name, final Kind kind) {
        return switch (kind) {
            case WORD -> RequiredArgumentBuilder.<CommandSourceStack, String>argument(name, StringArgumentType.word());
            case INTEGER ->
                RequiredArgumentBuilder.<CommandSourceStack, Integer>argument(name, IntegerArgumentType.integer());
            case BOOLEAN ->
                RequiredArgumentBuilder.<CommandSourceStack, Boolean>argument(name, BoolArgumentType.bool());
            case GREEDY, YIELDING, FLAGS ->
                RequiredArgumentBuilder.<CommandSourceStack, String>argument(name, StringArgumentType.greedyString());
        };
    }

    /**
     * Who may see and use a node: anyone holding the permission of any command that passes through
     * it. The command checks its own permission again when it runs.
     */
    private static Predicate<CommandSourceStack> requirement(final Set<Route> routes) {
        final List<String> distinct = new ArrayList<>();
        for (final Route route : routes) {
            final String permission = route.target().permission();
            if (permission == null) return stack -> true;
            if (!distinct.contains(permission)) distinct.add(permission);
        }
        final String[] permissions = distinct.toArray(new String[0]);
        return stack -> {
            final CommandSender sender = stack.getSender();
            for (final String permission : permissions) {
                if (sender.hasPermission(permission)) return true;
            }
            return false;
        };
    }

    private int run(final Route route, final int depth, final CommandContext<CommandSourceStack> context) {
        final CommandSender sender = context.getSource().getSender();
        final Target target = route.target();
        if (target.permission() != null && !sender.hasPermission(target.permission())) {
            sender.sendMessage(Component.text("You do not have permission to run this command.", NamedTextColor.RED));
            return 0;
        }
        final Map<String, Object> values = new HashMap<>();
        final String problem = bind(route, typedAfterRoot(context, depth), values);
        if (problem != null) {
            sender.sendMessage(Component.text(problem, NamedTextColor.RED));
            return 0;
        }

        final List<Binding> bindings = target.bindings();
        final Object[] arguments = new Object[bindings.size() + 1];
        arguments[0] = sender;
        for (int i = 0; i < bindings.size(); i++) {
            final Binding binding = bindings.get(i);
            final Object value = values.get(binding.key());
            arguments[i + 1] = value == null && binding.type() == boolean.class ? Boolean.FALSE : value;
        }
        try {
            target.method().invoke(target.handler(), arguments);
        } catch (final IllegalAccessException e) {
            throw new IllegalStateException(e);
        } catch (final InvocationTargetException e) {
            throw unwrap(e);
        }
        return com.mojang.brigadier.Command.SINGLE_SUCCESS;
    }

    /**
     * The line after the root label. The last {@code depth} parsed nodes are this tree's, ending at the
     * one that ran, so the first of them is where the line starts. Counting from the end holds however
     * the server reached the tree: Paper runs copies of these nodes, and {@code /execute ... run} adds
     * nodes of its own in front.
     */
    private static String typedAfterRoot(final CommandContext<CommandSourceStack> context, final int depth) {
        final List<ParsedCommandNode<CommandSourceStack>> nodes = context.getNodes();
        if (depth == 0 || nodes.size() < depth) return "";
        return context.getInput().substring(nodes.get(nodes.size() - depth).getRange().getStart());
    }

    /**
     * Reads {@code typed} against {@code route} into {@code values}, arguments by name and flags as
     * {@code --name}.
     *
     * @return why the line does not fit, or {@code null} when it does
     */
    private static @Nullable String bind(final Route route, final String typed, final Map<String, Object> values) {
        final int end = typed.length();
        int at = 0;
        boolean flagReached = false;
        for (final Part part : route.parts()) {
            at = skipSpaces(typed, at);
            if (part instanceof Literal) {
                at = wordEnd(typed, at);
                continue;
            }
            final Arg arg = (Arg) part;
            if (flagReached || at >= end) {
                if (arg.kind() == Kind.YIELDING && !arg.optional()) {
                    values.put(arg.name(), "");
                } else if (!arg.optional()) {
                    return "Missing <" + arg.name() + ">.";
                }
                continue;
            }
            switch (arg.kind()) {
                case GREEDY -> {
                    values.put(arg.name(), typed.substring(at));
                    at = end;
                }
                case YIELDING -> {
                    final int stop = flagStart(route, typed, at);
                    final String value = typed.substring(at, stop).stripTrailing();
                    if (!value.isEmpty() || !arg.optional()) {
                        values.put(arg.name(), value);
                    }
                    at = stop;
                }
                default -> {
                    final int stop = wordEnd(typed, at);
                    final String word = typed.substring(at, stop);
                    if (arg.optional() && route.flag(word) != null) {
                        flagReached = true;
                        continue;
                    }
                    final Object value = convert(arg.kind(), word);
                    if (value == null) {
                        return word + (arg.kind() == Kind.INTEGER ? " is not a whole number." : " is not true or false.");
                    }
                    values.put(arg.name(), value);
                    at = stop;
                }
            }
        }

        while (true) {
            at = skipSpaces(typed, at);
            if (at >= end) return null;
            final int stop = wordEnd(typed, at);
            final String word = typed.substring(at, stop);
            final Flag flag = route.flag(word);
            if (flag == null) {
                return route.target().flags().isEmpty() ? "Too many arguments: " + typed.substring(at)
                    : "Unknown flag " + word + ". This command takes " + describeFlags(route) + ".";
            }
            final String key = "--" + flag.name();
            if (values.containsKey(key)) return "Duplicate flag " + word + ".";
            at = stop;
            if (flag.presence()) {
                values.put(key, Boolean.TRUE);
                continue;
            }
            at = skipSpaces(typed, at);
            if (at >= end) return "Give a value after " + word + ".";
            final int valueEnd = wordEnd(typed, at);
            values.put(key, typed.substring(at, valueEnd));
            at = valueEnd;
        }
    }

    private static @Nullable Object convert(final Kind kind, final String word) {
        return switch (kind) {
            case INTEGER -> {
                try {
                    yield Integer.valueOf(word);
                } catch (final NumberFormatException e) {
                    yield null;
                }
            }
            case BOOLEAN -> "true".equals(word) ? Boolean.TRUE : "false".equals(word) ? Boolean.FALSE : null;
            default -> word;
        };
    }

    /**
     * Where the first of the route's own flags starts in {@code typed} from {@code from}, or the end.
     */
    private static int flagStart(final Route route, final String typed, final int from) {
        final int end = typed.length();
        int at = skipSpaces(typed, from);
        while (at < end) {
            final int stop = wordEnd(typed, at);
            if (route.flag(typed.substring(at, stop)) != null) return at;
            at = skipSpaces(typed, stop);
        }
        return end;
    }

    private static int skipSpaces(final String typed, final int from) {
        int at = from;
        while (at < typed.length() && typed.charAt(at) == ' ') at++;
        return at;
    }

    private static int wordEnd(final String typed, final int from) {
        final int space = typed.indexOf(' ', from);
        return space < 0 ? typed.length() : space;
    }

    private static @Nullable Suggest suggest(final Node node) {
        final Kind kind = Objects.requireNonNull(node.kind);
        if (kind == Kind.FLAGS || kind == Kind.YIELDING) {
            final Route route = node.route();
            final Suggester values = node.suggester;
            return (context, builder) -> {
                final SuggestionContext suggestionContext = new SuggestionContext(context.getSource().getSender(), context);
                final String typed = builder.getRemaining();
                final int flagAt = kind == Kind.FLAGS ? 0 : flagStart(route, typed, 0);
                if (flagAt < typed.length() || kind == Kind.FLAGS) {
                    suggestFlags(route, typed, flagAt, builder, suggestionContext);
                } else {
                    suggestValues(values, typed, true, builder, suggestionContext);
                    if (typed.startsWith("-", typed.lastIndexOf(' ') + 1)) {
                        suggestFlags(route, typed, typed.lastIndexOf(' ') + 1, builder, suggestionContext);
                    }
                }
            };
        }
        final Suggester values = node.suggester;
        if (values == null) return null;
        final boolean greedy = kind == Kind.GREEDY;
        return (context, builder) -> suggestValues(values, builder.getRemaining(), greedy, builder,
            new SuggestionContext(context.getSource().getSender(), context));
    }

    /**
     * Offers what {@code values} returns that starts with {@code typed}, ignoring case. For a greedy
     * argument each suggestion is offered from where the word being typed starts, so the client
     * replaces only that word and keeps what was typed before it.
     */
    private static void suggestValues(
        final @Nullable Suggester values, final String typed, final boolean greedy,
        final SuggestionsBuilder builder, final SuggestionContext context
    ) {
        if (values == null) return;
        final int cut = greedy ? typed.lastIndexOf(' ') + 1 : 0;
        final SuggestionsBuilder at = cut == 0 ? builder : builder.createOffset(builder.getStart() + cut);
        for (final String suggestion : values.suggest(context, typed)) {
            if (suggestion.regionMatches(true, 0, typed, 0, typed.length())) {
                at.suggest(suggestion.substring(cut));
            }
        }
        if (at != builder) {
            builder.add(at);
        }
    }

    /**
     * Completes the flag part of {@code typed}, which starts at {@code from}: a value when the word
     * before the cursor is a value flag, otherwise the spellings of flags not typed yet.
     */
    private static void suggestFlags(
        final Route route, final String typed, final int from, final SuggestionsBuilder builder,
        final SuggestionContext context
    ) {
        final int current = Math.max(from, typed.lastIndexOf(' ') + 1);
        final String word = typed.substring(current);
        final SuggestionsBuilder at = builder.createOffset(builder.getStart() + current);
        final String before = typed.substring(from, current).stripTrailing();
        final Flag pending = before.isEmpty() ? null : route.flag(before.substring(before.lastIndexOf(' ') + 1));
        if (pending != null && !pending.presence()) {
            final Suggester values = pending.suggester();
            if (values != null) {
                for (final String suggestion : values.suggest(context, word)) {
                    if (suggestion.regionMatches(true, 0, word, 0, word.length())) {
                        at.suggest(suggestion);
                    }
                }
            }
        } else {
            final Set<Flag> used = new HashSet<>();
            for (final String typedWord : before.split(" ")) {
                final Flag flag = route.flag(typedWord);
                if (flag != null) used.add(flag);
            }
            for (final Flag flag : route.target().flags()) {
                if (used.contains(flag)) continue;
                for (final String spelling : flag.spellings()) {
                    if (spelling.startsWith(word)) at.suggest(spelling);
                }
            }
        }
        builder.add(at);
    }

    private static String describeFlags(final Route route) {
        final List<String> flags = new ArrayList<>();
        for (final Flag flag : route.target().flags()) {
            final String spelling = flag.aliases().isEmpty() ? "--" + flag.name() : "-" + flag.aliases().getFirst();
            flags.add(flag.presence() ? spelling : spelling + " <" + flag.name() + ">");
        }
        return String.join(", ", flags);
    }

    /**
     * In Cloud's format, so the command list reads as it always has. A literal shows its first name
     * only, which keeps a clicked line typeable.
     */
    private static String syntax(final Route route) {
        final StringBuilder out = new StringBuilder(64);
        for (final Part part : route.parts()) {
            if (!out.isEmpty()) out.append(' ');
            switch (part) {
                case Literal literal -> out.append(literal.names().getFirst());
                case Arg arg ->
                    out.append(arg.optional() ? '[' : '<').append(arg.name()).append(arg.optional() ? ']' : '>');
            }
        }
        final List<Flag> flags = route.target().flags();
        if (!flags.isEmpty()) {
            if (!out.isEmpty()) out.append(' ');
            out.append('[');
            for (int i = 0; i < flags.size(); i++) {
                if (i > 0) out.append(" | ");
                out.append("--").append(flags.get(i).name());
                if (!flags.get(i).presence()) out.append(" [").append(flags.get(i).name()).append(']');
            }
            out.append(']');
        }
        return out.toString();
    }

    private static RuntimeException unwrap(final InvocationTargetException e) {
        final Throwable cause = e.getCause();
        if (cause instanceof RuntimeException runtime) return runtime;
        if (cause instanceof Error error) throw error;
        return new IllegalStateException(cause);
    }

    private static String where(final Method method) {
        return method.getDeclaringClass().getSimpleName() + "." + method.getName();
    }
}
