package dev.localchat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class FoolGameTest
{
   @Test
   void dealsSixRevealsLowestTrumpAndMovesIndicatorToBottom()
   {
      var deck = deckWithOpening("AH 7C 8C 9C 10C JC 6H 7D 8D 9D 10D JD QH");
      var game = FoolGame.deal(deck, 0);
      assertThat(game.view(0).hand()).containsExactlyElementsOf(deck.subList(0, 6));
      var opening = game.view(1);
      assertThat(opening.hand()).containsExactlyElementsOf(deck.subList(6, 12));
      assertThat(opening.legalCards()).containsExactlyElementsOf(opening.hand());
      assertThat(game.view(0).legalCards()).isEmpty();
      assertThat(opening.opponentCount()).isEqualTo(6);
      assertThat(opening.stockCount()).isEqualTo(24);
      assertThat(opening.indicator()).isEqualTo("QH");
      assertThat(opening.openerCard()).isEqualTo("6H");
      assertThat(opening.firstAttacker()).isEqualTo(1);
      assertThat(opening.cap()).isEqualTo(6);
      assertThat(game.stock().getFirst()).isEqualTo(deck.get(13));
      assertThat(game.stock().getLast()).isEqualTo("QH");
   }

   @Test
   void usesFallbackSeatWhenNeitherHandContainsTrump()
   {
      var deck = deckWithOpening("6C 7C 8C 9C 10C JC 6D 7D 8D 9D 10D JD AH");
      for (int seat : List.of(0, 1))
      {
         var view = FoolGame.deal(deck, seat).view(seat);
         assertThat(view.openerCard()).isNull();
         assertThat(view.actor()).isEqualTo(seat);
      }
   }

   @Test
   void alternatesPlayAndIncludesEarlierCoverInFinalPickup()
   {
      var start = bout(List.of("7C", "9S", "7D", "QC"), List.of("9C", "KH", "6D"), List.of());
      var led = start.move(0, "play", "7C");
      assertThatIllegalArgumentException().isThrownBy(() -> led.move(0, "play", "7D"));
      assertThat(led.view(1).legalCards()).containsExactlyInAnyOrder("9C", "KH");
      var covered = led.move(1, "play", "9C");
      assertThat(covered.view(0).legalCards()).containsExactlyInAnyOrder("9S", "7D");
      assertThatIllegalArgumentException().isThrownBy(() -> covered.move(0, "play", "QC"));
      var taking = covered.move(0, "play", "9S").move(1, "take", null);
      assertThat(taking.view(0).phase()).isEqualTo("taking");
      assertThat(taking.view(0).cap()).isEqualTo(3);
      assertThat(taking.view(1).legalCards()).isEmpty();
      assertThat(taking.view(0).legalCards()).containsExactly("7D");

      var earlyPickup = taking.move(0, "done", null);
      assertThat(earlyPickup.view(1).hand()).containsExactlyInAnyOrder("9C", "KH", "6D", "7C", "9S");
      var fullPickup = taking.move(0, "play", "7D");
      assertThat(fullPickup.view(1).hand()).containsExactlyInAnyOrder("KH", "6D", "7C", "9C", "9S", "7D");
      assertThat(fullPickup.view(0).table()).isEmpty();
      assertThat(fullPickup.view(1).boutEnd()).isEqualTo(
         new FoolGame.BoutEnd(1, true, 4, new FoolGame.Pair("7D", null)));
      assertThat(fullPickup.view(0).actor()).isZero();
      assertThat(fullPickup.bout()).isEqualTo(start.bout() + 1);
      assertThat(fullPickup.discardCount()).isEqualTo(start.discardCount());
   }

   @Test
   void requiresHigherTrumpToBeatTrumpAndChangesLeadOnSuccessfulDefense()
   {
      var start = bout(List.of("10H", "QC"), List.of("AS", "9H", "JH"), List.of());
      var led = start.move(0, "play", "10H");
      assertThat(led.view(1).legalCards()).containsExactly("JH");
      assertThatIllegalArgumentException().isThrownBy(() -> led.move(1, "play", "AS"));
      var next = led.move(1, "play", "JH").move(0, "done", null);
      assertThat(next.view(1).actor()).isEqualTo(1);
      assertThat(next.cap()).isEqualTo(1);
      assertThat(next.discardCount()).isEqualTo(start.discardCount() + 2);
      assertThat(next.view(0).boutEnd()).isEqualTo(
         new FoolGame.BoutEnd(1, false, 2, new FoolGame.Pair("10H", "JH")));
   }

   @Test
   void publicTablePreservesPlayOrderThroughCoversAndPickupThrows()
   {
      var start = bout(List.of("7C", "9S", "7D", "9D", "QC"),
         List.of("9C", "KH", "6D", "AS", "8C"), List.of());
      var led = start.move(0, "play", "7C");
      assertThat(led.view(0).table()).containsExactly(new FoolGame.Pair("7C", null));
      var covered = led.move(1, "play", "9C");
      assertThat(covered.view(0).table()).containsExactly(new FoolGame.Pair("7C", "9C"));
      var taking = covered.move(0, "play", "9S").move(1, "take", null);
      var thrown = taking.move(0, "play", "7D").move(0, "play", "9D");
      for (int seat : List.of(0, 1))
      {
         assertThat(thrown.view(seat).table()).containsExactly(
            new FoolGame.Pair("7C", "9C"), new FoolGame.Pair("9S", null),
            new FoolGame.Pair("7D", null), new FoolGame.Pair("9D", null));
      }
      var pickedUp = thrown.move(0, "done", null);
      assertThat(pickedUp.view(0).table()).isEmpty();
      assertThat(pickedUp.view(1).table()).isEmpty();
      assertThat(pickedUp.view(1).hand()).contains("7C", "9C", "9S", "7D", "9D");
   }

   @Test
   void drawsForTheOldAttackerFirstAndKeepsTrumpWhenIndicatorIsDrawn()
   {
      var start = bout(List.of("7C", "8D", "9D", "JD", "QD", "KD"),
         List.of("9C", "6D", "7D", "10D", "AD", "AS"), List.of("6S", "AH"));
      var next = start.move(0, "play", "7C").move(1, "play", "9C").move(0, "done", null);
      assertThat(next.view(0).hand()).hasSize(6).contains("6S");
      assertThat(next.view(1).hand()).hasSize(6).contains("AH");
      assertThat(next.view(1).indicator()).isNull();
      assertThat(next.trump()).isEqualTo("H");
      assertThat(next.result()).isNull();
   }

   @Test
   void resolvesLastCardsAfterTheTableAndRefill()
   {
      var start = bout(List.of("7C"), List.of("9C"), List.of());
      var led = start.move(0, "play", "7C");
      assertThat(led.result()).isNull();
      assertThat(led.move(1, "play", "9C").result()).isEqualTo(new FoolGame.Result(null, "draw"));
      assertThat(led.move(1, "take", null).result()).isEqualTo(new FoolGame.Result(0, "cards"));

      var withStock = bout(List.of("7C"), List.of("9C"), List.of("AH"));
      var resolved = withStock.move(0, "play", "7C").move(1, "play", "9C");
      assertThat(resolved.view(0).hand()).containsExactly("AH");
      assertThat(resolved.result()).isEqualTo(new FoolGame.Result(1, "cards"));
   }

   @Test
   void eitherPlayerMayResignAndAnEndedGameRejectsMoves()
   {
      var start = bout(List.of("7C"), List.of("9C"), List.of());
      for (int seat : List.of(0, 1))
      {
         var ended = start.move(seat, "resign", null);
         assertThat(ended.view(0).result()).isEqualTo(new FoolGame.Result(1 - seat, "resign"));
         assertThat(ended.view(0).actor()).isNull();
         assertThatIllegalArgumentException().isThrownBy(() -> ended.move(0, "play", "7C"));
      }
   }

   private static FoolGame bout(List<String> attacker, List<String> defender, List<String> stock)
   {
      int discarded = 36 - attacker.size() - defender.size() - stock.size();
      return new FoolGame(List.of(attacker, defender), stock, "H", null, 0, 0, "lead",
         List.of(), Math.min(6, defender.size()), 7, discarded, null, null);
   }

   private static List<String> deckWithOpening(String opening)
   {
      var cards = new ArrayList<>(List.of(opening.split(" ")));
      for (String suit : List.of("C", "D", "H", "S"))
      {
         for (String rank : List.of("6", "7", "8", "9", "10", "J", "Q", "K", "A"))
         {
            if (!cards.contains(rank + suit))
            {
               cards.add(rank + suit);
            }
         }
      }
      return cards;
   }
}
