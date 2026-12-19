package dev.chunker.command;

import java.util.List;
import java.util.Locale;

import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraftforge.common.DimensionManager;

import dev.chunker.area.Selection;
import dev.chunker.server.ChunkAccess;

public class Selections {

    public static final List<String> EDITS = List
        .of("world", "center", "radius", "shape", "pattern", "corners", "spawn", "worldborder", "limit", "selection");

    private Selections() {}

    public static Selection edit(ICommandSender sender, Selection current, String[] args) {
        String key = args[0].toLowerCase(Locale.ROOT);
        switch (key) {
            case "world" -> {
                require(args, 2, 2);
                return current.world(dimension(args[1]));
            }
            case "center" -> {
                if (args.length == 1 && sender instanceof EntityPlayer player)
                    return current.center(player.posX, player.posZ);
                require(args, 3, 3);
                var pos = sender.getPlayerCoordinates();
                return current.center(coordinate(args[1], pos.posX), coordinate(args[2], pos.posZ));
            }
            case "radius" -> {
                require(args, 2, 3);
                double x = radius(args[1], current.radiusX());
                return current.withRadii(x, args.length == 3 ? radius(args[2], current.radiusZ()) : x);
            }
            case "shape" -> {
                require(args, 2, 2);
                return current.shape(args[1]);
            }
            case "pattern" -> {
                require(args, 2, 3);
                String pattern = args[1].toLowerCase(Locale.ROOT);
                if (args.length == 3 && !pattern.equals("csv")) throw usage();
                return current.pattern(pattern + (args.length == 3 ? ":" + args[2] : ""));
            }
            case "corners" -> {
                require(args, 5, 5);
                double x1 = blocks(args[1]), z1 = blocks(args[2]);
                double x2 = blocks(args[3]), z2 = blocks(args[4]);
                double rx = Math.abs(x2 - x1) / 2, rz = Math.abs(z2 - z1) / 2;
                return current.center((x1 + x2) / 2, (z1 + z2) / 2)
                    .radius(rx, rz)
                    .shape(rx == rz ? "square" : "rectangle");
            }
            case "spawn" -> {
                require(args, 1, 1);
                int dimension = current.dimension();
                if (!DimensionManager.isDimensionRegistered(dimension) && DimensionManager.getWorld(dimension) == null)
                    throw new CommandException("chunker.dimension", dimension);
                var spawn = ChunkAccess.loadWorld(dimension)
                    .getSpawnPoint();
                return current.center(spawn.posX, spawn.posZ);
            }
            case "worldborder" -> {
                require(args, 1, 1);
                return current.center(0, 0)
                    .shape("square")
                    .radius(Selection.WORLD_LIMIT, Selection.WORLD_LIMIT);
            }
            case "limit" -> {
                require(args, 2, 2);
                return current.limit(Integer.parseInt(args[1]));
            }
            case "selection" -> {
                require(args, 1, 1);
                return current;
            }
            default -> throw usage();
        }
    }

    public static Selection start(Selection current, String[] args) {
        require(args, 1, 7);
        if (args.length == 4) throw usage();
        if (args.length >= 2 && !args[1].equals("*")) current = current.world(dimension(args[1]));
        if (args.length >= 3) current = current.shape(args[2]);
        if (args.length >= 5) current = current.center(blocks(args[3]), blocks(args[4]));
        if (args.length >= 6) {
            double x = blocks(args[5]);
            current = args.length == 7 ? current.withRadii(x, blocks(args[6])) : current.radius(x, x);
        }
        return current;
    }

    public static void require(String[] args, int min, int max) {
        if (args.length < min || args.length > max) throw usage();
    }

    public static WrongUsageException usage() {
        return new WrongUsageException("chunker.usage");
    }

    public static int dimension(String value) {
        String key = value.toLowerCase(Locale.ROOT);
        switch (key) {
            case "overworld", "world", "minecraft:overworld" -> {
                return 0;
            }
            case "nether", "the_nether", "minecraft:the_nether" -> {
                return -1;
            }
            case "end", "the_end", "minecraft:the_end" -> {
                return 1;
            }
            default -> {
                for (var world : DimensionManager.getWorlds()) {
                    if (world.provider.getDimensionName()
                        .replace(' ', '_')
                        .equalsIgnoreCase(value)) return world.provider.dimensionId;
                }
                if (key.startsWith("dim")) key = key.substring(3);
                return Integer.parseInt(key);
            }
        }
    }

    private static double coordinate(String input, int base) {
        if (!input.startsWith("~")) return blocks(input);
        return base + (input.length() == 1 ? 0 : blocks(input.substring(1)));
    }

    private static double radius(String input, double base) {
        double value = blocks(input);
        return input.startsWith("+") || input.startsWith("-") ? base + value : value;
    }

    public static double blocks(String input) {
        if (input.isEmpty()) throw usage();
        int scale = switch (Character.toLowerCase(input.charAt(input.length() - 1))) {
            case 'c' -> 16;
            case 'r' -> 512;
            case 'k' -> 1000;
            default -> 1;
        };
        double result = scale * Double.parseDouble(scale == 1 ? input : input.substring(0, input.length() - 1));
        if (!Double.isFinite(result) || Math.abs(result) > Selection.WORLD_LIMIT) throw usage();
        return result;
    }
}
