package dev.localchat;

import java.util.List;

record Room(String id, String name)
{
   static final List<Room> ROOMS = List.of(
      new Room("general", "General"),
      new Room("java", "Java")
   );

   static boolean exists(String id)
   {
      return ROOMS.stream().anyMatch(room -> room.id().equals(id));
   }
}
