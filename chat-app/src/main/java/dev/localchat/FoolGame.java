package dev.localchat;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** The private, persisted state of a two-player deal. Only View may be sent to a player. */
record FoolGame(List<List<String>> hands, List<String> stock, String trump, String openerCard,
                int firstAttacker, int attacker, String phase, List<Pair> table, int cap,
                int bout, int discardCount, Result result, BoutEnd boutEnd)
{
   private static final List<String> RANKS = List.of("6", "7", "8", "9", "10", "J", "Q", "K", "A");
   private static final SecureRandom RANDOM = new SecureRandom();

   record Pair(String attack, String cover)
   {
   }

   record Result(Integer winner, String reason)
   {
   }

   record BoutEnd(int defender, boolean pickup, int cardCount, Pair lastPair)
   {
   }

   record View(List<String> hand, int opponentCount, List<Pair> table, int stockCount,
               String trump, String indicator, String openerCard, int firstAttacker,
               int attacker, Integer actor, String phase, int cap, int bout,
               int discardCount, List<String> legalCards, Result result, BoutEnd boutEnd)
   {
   }

   FoolGame
   {
      hands = hands.stream().map(List::copyOf).toList();
      stock = List.copyOf(stock);
      table = List.copyOf(table);
   }

   static FoolGame deal()
   {
      List<String> deck = new ArrayList<>(36);
      for (String suit : List.of("C", "D", "H", "S"))
      {
         for (String rank : RANKS)
         {
            deck.add(rank + suit);
         }
      }
      Collections.shuffle(deck, RANDOM);
      return deal(deck, RANDOM.nextInt(2));
   }

   static FoolGame deal(List<String> deck, int fallbackAttacker)
   {
      List<List<String>> hands = List.of(deck.subList(0, 6), deck.subList(6, 12));
      String indicator = deck.get(12);
      List<String> stock = new ArrayList<>(deck.subList(13, 36));
      stock.add(indicator);
      String trump = suit(indicator);
      String opener = RANKS.stream().map(rank -> rank + trump)
         .filter(card -> hands.get(0).contains(card) || hands.get(1).contains(card))
         .findFirst().orElse(null);
      int attacker = fallbackAttacker;
      if (opener != null)
      {
         attacker = hands.get(0).contains(opener) ? 0 : 1;
      }
      return new FoolGame(hands, stock, trump, opener, attacker, attacker, "lead",
         List.of(), 6, 1, 0, null, null);
   }

   View view(int seat)
   {
      checkSeat(seat);
      return new View(hands.get(seat), hands.get(1 - seat).size(), table, stock.size(), trump,
         stock.isEmpty() ? null : stock.getLast(), openerCard, firstAttacker, attacker,
         result == null ? actor() : null, phase, cap, bout, discardCount, legalCards(seat), result, boutEnd);
   }

   FoolGame move(int seat, String action, String card)
   {
      checkSeat(seat);
      if (result != null)
      {
         throw ChatFeedback.foolEnded.rejection();
      }
      if ("resign".equals(action))
      {
         return new FoolGame(hands, stock, trump, openerCard, firstAttacker, attacker, "finished",
            table, cap, bout, discardCount, new Result(1 - seat, "resign"), null);
      }
      if (actor() != seat)
      {
         throw ChatFeedback.foolWaitTurn.rejection();
      }
      if ("play".equals(action))
      {
         return play(seat, card);
      }
      if ("take".equals(action) && phase.equals("defend"))
      {
         return afterPlay(hands, table, "taking");
      }
      if ("done".equals(action) && (phase.equals("add") || phase.equals("taking")))
      {
         return resolveBout(hands, table, phase.equals("taking"));
      }
      throw ChatFeedback.foolIllegalAction.rejection();
   }

   private static void checkSeat(int seat)
   {
      if (seat != 0 && seat != 1)
      {
         throw ChatFeedback.foolUnknownPlayer.rejection();
      }
   }

   private int actor()
   {
      return phase.equals("defend") ? 1 - attacker : attacker;
   }

   private List<String> legalCards(int seat)
   {
      if (result != null || actor() != seat)
      {
         return List.of();
      }
      List<String> hand = hands.get(seat);
      return switch (phase)
      {
         case "lead" -> hand;
         case "defend" -> hand.stream().filter(card -> beats(card, table.getLast().attack())).toList();
         case "add", "taking" -> hand.stream().filter(this::matchesTableRank).toList();
         default -> throw new IllegalStateException("Unknown bout phase.");
      };
   }

   private static String suit(String card)
   {
      return card.substring(card.length() - 1);
   }

   private static String rank(String card)
   {
      return card.substring(0, card.length() - 1);
   }

   private boolean beats(String cover, String attack)
   {
      if (suit(cover).equals(suit(attack)))
      {
         return RANKS.indexOf(rank(cover)) > RANKS.indexOf(rank(attack));
      }
      return suit(cover).equals(trump);
   }

   private boolean matchesTableRank(String card)
   {
      String rank = rank(card);
      return table.stream().anyMatch(pair -> rank.equals(rank(pair.attack()))
         || (pair.cover() != null && rank.equals(rank(pair.cover()))));
   }

   private FoolGame play(int seat, String card)
   {
      if (card == null || !legalCards(seat).contains(card))
      {
         throw ChatFeedback.foolIllegalCard.rejection();
      }
      List<List<String>> nextHands = new ArrayList<>(hands);
      List<String> hand = new ArrayList<>(hands.get(seat));
      hand.remove(card);
      nextHands.set(seat, hand);
      List<Pair> nextTable = new ArrayList<>(table);
      if (phase.equals("defend"))
      {
         Pair attack = nextTable.removeLast();
         nextTable.add(new Pair(attack.attack(), card));
         return afterPlay(nextHands, nextTable, "add");
      }
      nextTable.add(new Pair(card, null));
      return afterPlay(nextHands, nextTable, phase.equals("taking") ? "taking" : "defend");
   }

   private FoolGame afterPlay(List<List<String>> nextHands, List<Pair> nextTable, String nextPhase)
   {
      if (!nextPhase.equals("defend") && (nextTable.size() == cap || nextHands.get(attacker).isEmpty()))
      {
         return resolveBout(nextHands, nextTable, nextPhase.equals("taking"));
      }
      return new FoolGame(nextHands, stock, trump, openerCard, firstAttacker, attacker, nextPhase,
         nextTable, cap, bout, discardCount, null, null);
   }

   private FoolGame resolveBout(List<List<String>> playedHands, List<Pair> playedTable, boolean pickup)
   {
      int defender = 1 - attacker;
      List<List<String>> nextHands = List.of(new ArrayList<>(playedHands.get(0)),
         new ArrayList<>(playedHands.get(1)));
      List<String> tableCards = new ArrayList<>();
      for (Pair pair : playedTable)
      {
         tableCards.add(pair.attack());
         if (pair.cover() != null)
         {
            tableCards.add(pair.cover());
         }
      }
      int nextDiscardCount = discardCount;
      if (pickup)
      {
         nextHands.get(defender).addAll(tableCards);
      }
      else
      {
         nextDiscardCount += tableCards.size();
      }
      int drawn = 0;
      for (int seat : List.of(attacker, defender))
      {
         List<String> hand = nextHands.get(seat);
         while (hand.size() < 6 && drawn < stock.size())
         {
            hand.add(stock.get(drawn++));
         }
      }
      List<String> remaining = stock.subList(drawn, stock.size());
      Result outcome = null;
      if (remaining.isEmpty())
      {
         boolean firstOut = nextHands.get(0).isEmpty();
         boolean secondOut = nextHands.get(1).isEmpty();
         if (firstOut && secondOut)
         {
            outcome = new Result(null, "draw");
         }
         else if (firstOut || secondOut)
         {
            outcome = new Result(firstOut ? 0 : 1, "cards");
         }
      }
      int nextAttacker = pickup ? attacker : defender;
      int nextCap = Math.min(6, nextHands.get(1 - nextAttacker).size());
      return new FoolGame(nextHands, remaining, trump, openerCard, firstAttacker, nextAttacker,
         outcome == null ? "lead" : "finished", List.of(), nextCap, outcome == null ? bout + 1 : bout,
         nextDiscardCount, outcome, new BoutEnd(defender, pickup, tableCards.size(), playedTable.getLast()));
   }
}
